import copy
import ctypes
import json
import os
import time

import yt_dlp
from yt_dlp.utils import DownloadCancelled

# The WebView JS-challenge provider below is an enhancement, not a
# requirement: flat search needs no JS at all, and a full YouTube check can
# fall back to yt-dlp's JS-less clients. Guard the import so an engine too
# old (or too new) for the EJS provider API degrades to that path instead
# of failing to import this glue module and bricking every request.
try:
    from yt_dlp.extractor.youtube.jsc._builtin.ejs import EJSBaseJCP
    from yt_dlp.extractor.youtube.jsc.provider import JsChallengeProviderError, register_preference, register_provider
except Exception:
    EJSBaseJCP = None
    JsChallengeProviderError = Exception

_lib = None
_last = {}
_warned = []
_errors = []
_KEEP = 20 * 60


def call(message):
    global _lib
    if _lib is None:
        lib = ctypes.CDLL('libampy.so')
        lib.am_call.restype = ctypes.c_void_p
        lib.am_call.argtypes = [ctypes.c_char_p]
        lib.am_free.argtypes = [ctypes.c_void_p]
        _lib = lib
    pointer = _lib.am_call(json.dumps(message).encode('utf-8'))
    if not pointer:
        return ''
    try:
        return ctypes.string_at(pointer).decode('utf-8', 'replace')
    finally:
        _lib.am_free(pointer)


if EJSBaseJCP is not None:
    try:
        @register_provider
        class AbsentWebViewJCP(EJSBaseJCP):
            PROVIDER_NAME = 'webview'
            JS_RUNTIME_NAME = 'webview'

            def is_available(self):
                return self._available

            def _run_js_runtime(self, stdin, /):
                answer = json.loads(call({'op': 'js', 'code': stdin}) or '{}')
                if 'out' not in answer:
                    raise JsChallengeProviderError(answer.get('error') or 'the JavaScript engine gave no answer')
                return answer['out']


        @register_preference(AbsentWebViewJCP)
        def _prefer(provider, requests):
            return 1000
    except Exception:
        # Already registered, or the provider API changed under us: the
        # JS-less client fallback still covers search and audio checks.
        pass


class _Logger:
    def debug(self, text):
        pass

    def info(self, text):
        pass

    def warning(self, text):
        _warned.append(text)
        if 'Requested format is not available' not in text and 'ffmpeg' not in text:
            call({'op': 'log', 'level': 'warning', 'text': text})

    def error(self, text):
        _errors.append(text)
        call({'op': 'log', 'level': 'error', 'text': text})


class _Progress:
    def __init__(self):
        self.last = 0.0

    def __call__(self, status):
        now = time.monotonic()
        finished = status.get('status') == 'finished'
        if not finished and now - self.last < 0.15:
            return
        self.last = now
        answer = call({
            'op': 'progress',
            'done': status.get('downloaded_bytes') or 0,
            'total': status.get('total_bytes') or status.get('total_bytes_estimate') or 0,
        })
        if answer == 'stop':
            raise DownloadCancelled('cancelled')


def _options(request, **extra):
    options = {
        'quiet': True,
        'no_warnings': False,
        'noprogress': True,
        'logger': _Logger(),
        'color': {'stdout': 'no_color', 'stderr': 'no_color'},
        'noplaylist': True,
        'playlist_items': '1:30',
        'ignore_no_formats_error': True,
        'js_runtimes': {},
        'cachedir': request['cache'],
        'socket_timeout': 20,
        'retries': 3,
        'fragment_retries': 5,
        'extractor_retries': 2,
        'concurrent_fragment_downloads': 4,
        'overwrites': True,
        'format': lambda context: [],
    }
    # Explicit player clients, used by the audio path to ask for yt-dlp's
    # JS-less 'visionos' client first (direct https AAC streams, no player
    # JS challenge through the borrowed WebView). Absent means yt-dlp's own
    # defaults, as YTDLnis leaves them when the user configured none.
    clients = request.get('player_clients')
    if isinstance(clients, (list, tuple)) and clients:
        options['extractor_args'] = {'youtube': {'player_client': [str(client) for client in clients]}}
    if request.get('flat'):
        # Listing/search only: return flat playlist entries (id, title, page)
        # for the requested window instead of fully extracting every hit
        # (formats, player JS challenges, ...). That full extraction of a
        # dozen videos is what made search take minutes. Bounded retries
        # keep a stalled listing from hanging the single python lock.
        # lazy_playlist + ignoreerrors mirror YTDLnis data fetching: only
        # the entries in the requested window are materialized, and one
        # broken entry does not fail the whole listing (_check below turns
        # a totally empty, error-logged listing back into a real error).
        options['extract_flat'] = 'in_playlist'
        options['playlist_items'] = request.get('playlist_items') or '1:10'
        options['lazy_playlist'] = True
        options['ignoreerrors'] = True
        options['socket_timeout'] = 10
        options['retries'] = 1
        options['extractor_retries'] = 1
    options.update(extra)
    return options


def _entries(info):
    if info.get('_type') == 'playlist':
        found = [entry for entry in (info.get('entries') or []) if entry]
        for entry in found:
            # Only inherit extractor identity. Inheriting webpage_url /
            # original_url from the playlist info is wrong per entry: for
            # a ytsearch listing that value is the synthetic search string
            # ('ytsearch10:...'), and for a playlist link it is the playlist
            # page itself. Either way the per-entry page URL (entry['url'])
            # was shadowed and every search hit was discarded downstream
            # as a non-http page, leaving an empty library.
            for key in ('extractor', 'extractor_key'):
                if entry.get(key) is None and info.get(key) is not None:
                    entry[key] = info[key]
        return found
    return [info]


def _page(entry):
    url = entry.get('url') or ''
    webpage = entry.get('webpage_url') or ''
    # Flat entries are stubs whose own 'url' is the item page; a full
    # extraction's 'url' may be a media stream, so webpage_url wins there.
    if entry.get('_type') == 'url' and isinstance(url, str) and url.startswith('http'):
        return url
    if isinstance(webpage, str) and webpage.startswith('http'):
        return webpage
    if isinstance(url, str) and url.startswith('http'):
        return url
    ident = entry.get('id')
    site = str(entry.get('extractor_key') or entry.get('extractor') or '').lower()
    if ident and 'youtube' in site:
        return 'https://www.youtube.com/watch?v=' + str(ident)
    return webpage if isinstance(webpage, str) else ''


def _formats(entry):
    found = entry.get('formats')
    if found is None:
        found = [entry] if entry.get('url') else []
    return [item for item in found if not (item.get('vcodec') == 'none' and item.get('acodec') == 'none') and item.get('ext') != 'mhtml' and not item.get('has_drm')]


def _unique(urls, limit):
    found = []
    for url in urls:
        if url and url not in found:
            found.append(url)
    return found[:limit]


def _previews(entry):
    pictures = [item for item in (entry.get('thumbnails') or []) if item.get('url')]
    sized = sorted((item for item in pictures if 200 <= (item.get('width') or 0) <= 800), key=lambda item: item['width'])
    return _unique([entry.get('thumbnail')] + [item['url'] for item in sized] + [item['url'] for item in reversed(pictures)], 5)


def _picture(entry):
    pictures = [item['url'] for item in (entry.get('thumbnails') or []) if item.get('url')]
    return _unique(list(reversed(pictures))[:2] + [entry.get('thumbnail')], 3)


def _describe(entry):
    formats = _formats(entry)
    rows = [{
        'id': item.get('format_id') or '0',
        'ext': item.get('ext'),
        'v': item.get('vcodec'),
        'a': item.get('acodec'),
        'w': item.get('width'),
        'h': item.get('height'),
        'fps': item.get('fps'),
        'tbr': item.get('tbr'),
        'abr': item.get('abr'),
        'size': item.get('filesize') or item.get('filesize_approx'),
        'proto': item.get('protocol'),
        'ch': item.get('audio_channels'),
        'note': item.get('format_note'),
        'url': item.get('url'),
    } for item in formats]
    picture = [] if rows else _picture(entry)
    title = entry.get('title') or ''
    caption = (entry.get('description') or '').strip().split('\n')[0][:120]
    if caption and (not title or title.startswith(('Video by ', 'Post by ', 'Photo by '))):
        title = caption
    return {
        'title': title,
        'duration': entry.get('duration'),
        'thumbnails': _previews(entry),
        'formats': rows,
        'pictures': [picture] if picture else [],
        # Per-item identity for flat search hits, where usually only
        # id/title/url are present and there are no formats yet. The
        # single-video page is what preview/import must act on, not the
        # search URL the hits came from.
        'id': entry.get('id') or '',
        'page': _page(entry),
        'url': entry.get('url') or '',
        'site': entry.get('extractor_key') or entry.get('extractor') or '',
    }


_ERROR_HINTS = (
    'unable to download', 'unable to extract', 'http error', 'sign in to confirm',
    'please log in', 'not a bot', 'timed out', 'unsupported url', 'no suitable extractor',
    'getaddrinfo', 'network is unreachable', 'connection refused', 'connection reset',
    'remote end closed', 'too many requests', 'age-restricted',
)


def _check(request):
    _warned.clear()
    _errors.clear()
    with yt_dlp.YoutubeDL(_options(request)) as ydl:
        info = ydl.extract_info(request['url'], download=False)
        # Flat listing entries are tiny already; keep their url/webpage_url
        # fields untouched (sanitize_info may prune some of them).
        if not request.get('flat'):
            info = ydl.sanitize_info(info)
    entries = _entries(info)
    if not entries:
        # With ignoreerrors a blocked/failed listing can come back empty
        # instead of raising. Surface the logged reason so the caller can
        # show it; a genuinely empty result has no such log line.
        bad = next((text for text in (_errors + _warned) if any(hint in text.lower() for hint in _ERROR_HINTS)), None)
        if bad:
            raise RuntimeError(bad)
    if entries and not any(_formats(entry) for entry in entries):
        bot = next((text for text in (_errors + _warned) if 'not a bot' in text or 'HTTP Error 429' in text), None)
        if bot:
            raise RuntimeError('not a bot: ' + bot)
    _last.clear()
    _last.update(url=request['url'], entries=entries, at=time.monotonic())
    items = [_describe(entry) for entry in entries]
    title = info.get('title') or ''
    if len(items) == 1 or not title or title.startswith(('Video by ', 'Post by ', 'Photo by ')):
        title = next((item['title'] for item in items if item['title']), title)
    return {
        'title': title,
        'thumbnails': _previews(info) or next((item['thumbnails'] for item in items if item['thumbnails']), []),
        'site': info.get('extractor_key'),
        'items': items,
    }


def _entry(request):
    if _last.get('url') != request['url'] or time.monotonic() - _last.get('at', 0) > _KEEP:
        _check(request)
    return copy.deepcopy(_last['entries'][request['item']])


def _fetch(request):
    entry = _entry(request)
    wanted = request['format']

    def choose(context):
        formats = context['formats']
        exact = [item for item in formats if item.get('format_id') == wanted]
        return exact[:1] or (formats[:1] if len(formats) == 1 else [])

    options = _options(request, format=choose, outtmpl={'default': request['out'] + '.%(ext)s'}, progress_hooks=[_Progress()])
    with yt_dlp.YoutubeDL(options) as ydl:
        done = ydl.process_ie_result(entry, download=True)
        path = next((item.get('filepath') for item in done.get('requested_downloads') or [] if item.get('filepath')), None)
    if not path or not os.path.exists(path):
        raise RuntimeError('the download left no file')
    return {'path': path}


def _download_picture(request):
    progress = _Progress()
    with yt_dlp.YoutubeDL(_options(request)) as ydl:
        response = None
        for source in request['srcs']:
            try:
                response = ydl.urlopen(source)
                break
            except Exception as error:
                call({'op': 'log', 'level': 'warning', 'text': f'picture failed: {error}'})
        if response is None:
            raise RuntimeError('no picture could be downloaded')
        total = int(response.headers.get('Content-Length') or 0)
        done = 0
        with open(request['out'], 'wb') as output:
            while True:
                chunk = response.read(1 << 16)
                if not chunk:
                    break
                output.write(chunk)
                done += len(chunk)
                progress({'status': 'downloading', 'downloaded_bytes': done, 'total_bytes': total})
    return {'path': request['out']}


_OPS = {'check': _check, 'fetch': _fetch, 'picture': _download_picture}


def serve():
    try:
        request = json.loads(call({'op': 'request'}))
        result = {'ok': True, 'data': _OPS[request['op']](request)}
    except DownloadCancelled:
        result = {'ok': False, 'cancelled': True, 'error': 'cancelled'}
    except BaseException as error:
        result = {'ok': False, 'error': str(error) or type(error).__name__}
    call({'op': 'result', 'result': result})
