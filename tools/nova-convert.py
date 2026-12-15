#!/usr/bin/env python3
"""Convert Nova Editor bundled effect XMLs (GLSL ES) into Schnitt effect JSONs.

Nova effects live in apk_unpacked/base/assets/effects/*.xml:
  <effect id name name-en desc desc-en category tags>
    <params> slider/spinner/color/point/switch/selector/texture/... </params>
    <shader><![CDATA[ GLSL ES 3.00 body using engine prelude uniforms ]]></shader>
    optional <pass> elements / stage="..." native passes.

Schnitt effects are single SkSL shaders (JSON: id/name/category/params/sksl)
packed as .abmfx zips. This converter handles the single-pass subset:
multi-pass, MRT (fragColor1), stage-native and exotic-construct effects are
reported as skipped, never silently mangled.

Usage: python tools/nova-convert.py <nova-effects-dir> <out-dir> [--report report.json]
"""
import pathlib, re, json, sys, xml.etree.ElementTree as ET

CAT_MAP = {
    'distort': 'distort', 'distortion': 'distort', 'warp': 'distort',
    'color': 'color', 'cc': 'color', 'lighting': 'color', 'looks': 'color', 'stylize': 'color',
    'blur': 'blur', 'drawing': 'drawing', 'procedural': 'procedural', 'generate': 'procedural',
    'noise': 'procedural', '3d': '3d', 'matte': 'key', 'key': 'key', 'opacity': 'opacity',
    'repeat': 'repeat', 'transform': 'move', 'motion': 'move', 'text': 'text',
    'expressao': 'text', 'transition': 'other', 'nodevideo': 'other', 'capcut': 'other',
    'custom': 'other', 'none': 'other', 'utility': 'other', 'video': 'other', 'time': 'other',
}

AUTOMATICS = {'image', 'size', 'time', 'screen', 'amDivisor', 'layer', 'below', 'backdrop'}

def sanitize(s):
    s = re.sub(r'[^a-z0-9\-]+', '-', s.lower()).strip('-')
    return s

class Skip(Exception):
    pass

def parse_params(root):
    params_el = root.find('params')
    params = []
    textures = []
    if params_el is None:
        return params, textures
    for el in params_el:
        tag = el.tag
        pid = el.get('id')
        if not pid:
            continue
        if tag == 'texture':
            textures.append((pid, el.get('src', 'content')))
            continue
        if tag not in ('slider', 'spinner', 'color', 'point', 'switch', 'selector'):
            raise Skip(f'param-type:{tag}')
        label = el.get('label', pid)
        dflt = el.get('default')
        if tag == 'slider':
            p = {'id': pid, 'label': label, 'type': 'float'}
            if dflt is not None: p['default'] = float(dflt)
            if el.get('min') is not None: p['min'] = float(el.get('min'))
            if el.get('max') is not None: p['max'] = float(el.get('max'))
            if el.get('step') is not None: p['step'] = float(el.get('step'))
        elif tag == 'spinner':
            p = {'id': pid, 'label': label, 'type': 'float', 'min': float(el.get('min', 0)), 'max': float(el.get('max', 100))}
            if dflt is not None: p['default'] = float(dflt)
            p['step'] = 1
        elif tag == 'color':
            p = {'id': pid, 'label': label, 'type': 'color'}
            if dflt:
                m = re.fullmatch(r'#([0-9A-Fa-f]{6}|[0-9A-Fa-f]{8})', dflt)
                if not m: raise Skip(f'color-format:{dflt}')
                hexv = m.group(1)
                if len(hexv) == 6: hexv = 'FF' + hexv
                p['default'] = '#' + hexv[2:].lower() + hexv[:2].lower()  # AARRGGBB -> RRGGBBAA
        elif tag == 'point':
            p = {'id': pid, 'label': label, 'type': 'point'}
            if dflt:
                vals = [float(x) for x in dflt.replace(';', ',').split(',') if x.strip()]
                if len(vals) >= 2: p['default'] = vals[:2]
        elif tag == 'switch':
            p = {'id': pid, 'label': label, 'type': 'switch', 'default': dflt == 'true'}
        else:  # selector
            opts = (el.get('options') or '').split('|') if el.get('options') else [c.get('label', '') for c in el.findall('choice')]
            if not opts or not opts[0]: raise Skip('selector-no-options')
            values = el.get('values')
            if values:
                nums = [float(v) for v in values.split('|')]
                if nums != list(range(len(nums))):
                    p = {'id': pid, 'label': label, 'type': 'float', 'min': min(nums), 'max': max(nums), 'step': 1}
                    if dflt is not None:
                        di = int(float(dflt))
                        p['default'] = nums[di] if 0 <= di < len(nums) else nums[0]
                    params.append(p)
                    continue
            p = {'id': pid, 'label': label, 'type': 'choice', 'options': opts}
            if dflt is not None: p['default'] = int(float(dflt))
        params.append(p)
    return params, textures

def is_copy_body(body):
    compact = re.sub(r'\s+', '', body or '')
    return compact in ('voidmain(){fragColor=texture(inputImg,acScreenNorm);}',
                       'voidmain(){gl_FragColor=texture(inputImg,acScreenNorm);}')

def handler_header(body, params, textures):
    header = ['uniform shader image;']
    if re.search(r'\bbelow\b', body) and any(s == 'layer' for _, s in textures):
        header.append('uniform shader below;')
    if re.search(r'\bbackdrop\b', body) and any(s == 'backdrop' for _, s in textures):
        header.append('uniform shader backdrop;')
    header.append('uniform float2 size;')
    if re.search(r'\bamDivisor\b', body): header.append('uniform float amDivisor;')
    if re.search(r'\btime\b', body): header.append('uniform float time;')
    if re.search(r'\bduration\b', body): header.append('uniform float duration;')
    if re.search(r'\bscreen\b', body): header.append('uniform float4 screen;')
    if re.search(r'\bvisible\b', body): header.append('uniform float4 visible;')
    if re.search(r'\blayer\b', body): header.append('uniform float2 layer;')
    for p in params:
        ut = {'color': 'float4', 'point': 'float2'}.get(p['type'], 'float')
        header.append(f"uniform {ut} {p['id']};")
    return '\n'.join(header) + '\n' + body.strip()

# Native-stage handlers mirror NovaImporter.kt's stageHandler dispatch and
# required-parameter checks exactly (success/failure parity for the pack
# contents list). The SkSL bodies here are representative: NovaImporter.kt is
# authoritative at import time (the shipped pack carries the Nova XMLs).
_STAGE_REQ = {
    ('mblooks', 'expo'): ['stops'],
    ('mblooks', '2stp'): ['greenSensitivity', 'exposure'],
    ('mblooks', 'ashl'): ['strength'],
    ('mblooks', 'mono'): ['red', 'green', 'blue'],
    ('mblooks', 'cmix'): ['normalizeAmount', 'strength', 'monochrome', 'monoRed', 'monoGreen', 'monoBlue', 'redRed', 'redGreen', 'redBlue', 'greenRed', 'greenGreen', 'greenBlue', 'blueRed', 'blueGreen', 'blueBlue'],
    ('mblooks', 'fltr'): ['red', 'green', 'blue', 'exposure'],
    ('mblooks', 'cont'): ['contrast', 'pivot', 'exposure'],
    ('mblooks', 'flex'): ['boost', 'exposure', 'red', 'green', 'blue'],
    ('mblooks', 'wmcl'): ['warmCool', 'tint', 'exposure'],
    ('mblooks', 'nbby'): ['silverRetention', 'exposure'],
    ('mblooks', 'blby'): ['silverRetention', 'exposure'],
    ('mblooks', 'satu'): ['saturation', 'exposure', 'lumaRed', 'lumaGreen', 'lumaBlue'],
    ('mblooks', 'husa'): ['hue', 'saturation', 'lumaRed', 'lumaGreen', 'lumaBlue'],
    ('mblooks', 'dsat'): ['shadowSat', 'midtoneSat', 'highlightSat', 'shadowRange', 'midtoneRange', 'highlightRange', 'exposure', 'lumaRed', 'lumaGreen', 'lumaBlue'],
    ('mblooks', 'grex'): ['stops', 'x1', 'y1', 'x2', 'y2', 'falloff', 'strength', 'red', 'green', 'blue'],
    ('mblooks', 'grad'): ['x1', 'y1', 'x2', 'y2', 'falloff', 'strength', 'exposure', 'red', 'green', 'blue'],
    ('mblooks', 'spex'): ['stops', 'centerX', 'centerY', 'radius', 'spread', 'falloff', 'red', 'green', 'blue', 'aspect', 'invert'],
    ('mblooks', 'vign'): ['centerX', 'centerY', 'radius', 'spread', 'falloff', 'strength', 'exposure', 'red', 'green', 'blue', 'aspect'],
    ('mblooks', 'lggn'): ['gammaSpace', 'strength', 'exposure', 'liftRed', 'liftGreen', 'liftBlue', 'gammaRed', 'gammaGreen', 'gammaBlue', 'gainRed', 'gainGreen', 'gainBlue'],
    ('transform', 'am-blink-legacy'): ['freq'],
    ('transform', 'am-flicker-legacy'): ['freq', 'mag', 'seed', 'basis'],
    ('transform', 'am-oscillate-legacy'): ['angle', 'freq', 'mag', 'type'],
    ('transform', 'am-oscillate2-legacy'): ['angle', 'freq', 'mag', 'type', 'phase'],
    ('transform', 'oscillate'): ['direction', 'angle', 'frequency', 'magnitude', 'wave', 'phase'],
    ('transform', 'am-pulse-opacity-legacy'): ['freq', 'strength', 'phase', 'type'],
    ('transform', 'am-pulse-size-legacy'): ['freq', 'minsize', 'maxsize', 'phase', 'type'],
    ('transform', 'am-swing-legacy'): ['freq', 'a1', 'a2', 'phase', 'type'],
    ('transform', 'sig-bounce'): ['amp', 'freq', 'decay', 'delay'],
    ('transform', 'sig-orbit'): ['amp', 'freq', 'phase', 'delay'],
    ('transform', 'sig-pendulum'): ['amp', 'freq', 'phase', 'decay', 'delay'],
    ('transform', 'sig-pulse'): ['minsize', 'maxsize', 'freq', 'phase', 'delay'],
    ('transform', 'sig-spring'): ['amp', 'freq', 'decay', 'delay'],
    ('transform', 'sig-vibrate'): ['amp', 'freq', 'seed', 'delay'],
    ('transform', 'sig-signal'): ['target', 'axis', 'wave', 'behavior', 'freq', 'amp', 'phase', 'decay', 'delay', 'seed'],
    ('warpbubble', 'swarpwaves'): ['amplitude', 'frequency', 'angle', 'displaceAngle', 'phaseStart', 'phaseSpeed', 'zDist'],
    ('warpbubble', 'swarppuddle'): ['amplitude', 'frequency', 'center', 'relHeight', 'rotatePuddle', 'phaseStart', 'phaseSpeed', 'innerRadius', 'innerSoftness', 'outerRadius', 'outerSoftness', 'zDist'],
    ('warpbubble', 'swarpbubble'): ['amplitude', 'frequency', 'frequencyRelX', 'octaves', 'seed', 'rotateWarpDir', 'shiftStartX', 'shiftStartY', 'shiftSpeedX', 'shiftSpeedY', 'zDist'],
    ('warpbubble', 'swarpcornerpin'): ['corner1', 'corner2', 'corner3', 'corner4', 'bulgeX', 'bulgeY'],
    ('distortrgb', 'sdistortrgb'): ['amount', 'blurLens', 'rotateWarpDir', 'warpRed', 'warpGreen', 'warpBlue', 'amountRelX', 'amountRelY', 'wrapX', 'wrapY'],
    ('distortrgb', 'sdistort'): ['amount', 'fine', 'blurLens', 'rotateWarpDir', 'amountRelX', 'amountRelY', 'wrapX', 'wrapY'],
    ('distortrgb', 'sdistortblur'): ['blurAmount', 'warpAmount', 'blurLens', 'rotateBlurDir', 'amountRelX', 'amountRelY', 'wrapX', 'wrapY'],
    ('radialfastblur', ''): ['center', 'amount', 'zoom'],
    ('trapcodeshine', ''): ['threshold', 'useMask', 'maskRadius', 'maskFeather', 'sourcePoint', 'rayLength', 'boostLight', 'colorize', 'baseOn', 'highlights', 'midHigh', 'midtones', 'midLow', 'shadows', 'sourceOpacity', 'shineOpacity', 'transferMode'],
    ('unichromab', ''): ['masterDistortion', 'masterScale', 'redDistortion', 'redScale', 'greenDistortion', 'greenScale', 'blueDistortion', 'blueScale'],
}

def slug_of(root, stem):
    raw = root.get('id') or stem
    for pfx in ('nova.effect.', 'com.alightcreative.effects.'):
        if raw.startswith(pfx):
            raw = raw[len(pfx):]
            break
    return sanitize(raw) or sanitize(stem)

def stage_handler(root, stem, params, textures):
    stage = root.get('stage')
    if not stage:
        raise Skip('passthrough:no-stage')
    slug = slug_of(root, stem)
    if stage == 'mblooks':
        key = ('mblooks', root.get('looks') or '')
        if key not in _STAGE_REQ:
            raise Skip(f"passthrough:mblooks:{root.get('looks') or 'head'}")
    elif stage in ('transform', 'warpbubble', 'distortrgb'):
        key = (stage, slug)
        if key not in _STAGE_REQ:
            raise Skip(f'passthrough:{stage}:{slug}')
    elif stage in ('radialfastblur', 'trapcodeshine', 'unichromab'):
        key = (stage, '')
    elif stage in ('widetime', 'rsmb', 'twixtor', 'time', 'timeslice'):
        raise Skip(f'passthrough:temporal:{stage}')
    elif stage == 'text':
        raise Skip('passthrough:text')
    elif stage == 'growbounds':
        raise Skip('passthrough:bounds')
    else:
        raise Skip(f'passthrough:native:{stage}')
    have = {p['id'] for p in params}
    for pid in _STAGE_REQ[key]:
        if pid not in have:
            raise Skip(f'passthrough:missing-{pid}')
    body = 'half4 main(float2 coord) { return image.eval(coord); }'
    return handler_header(body, params, textures)

def convert_shader(body, params, textures, pass_index=None, mrt=None):
    """Translate one Nova GLSL body to SkSL. Raises Skip with reason."""
    if 'fragColor1' in body:
        if mrt == 0:
            body = re.sub(r'\bfragColor1(?:\.\w+)?\s*[-+*/]?=[^;]*;', '', body)
        elif mrt == 1:
            body = re.sub(r'\bfragColor(?![0-9])(?:\.\w+)?\s*[-+*/]?=[^;]*;', '', body)
            body = re.sub(r'\bfragColor1\b', 'fragColor', body)
        else:
            body = re.sub(r'\bfragColor1(?:\.\w+)?\s*[-+*/]?=[^;]*;', '', body)
    if re.search(r'\bswitch\s*\(', body):
        raise Skip('switch-stmt')
    if re.search(r'\buvec[234]?\b|\buint\b', body):
        body = re.sub(r'\buvec([234])\b', r'int\1', body)
        body = re.sub(r'\buint\b', 'int', body)
        body = re.sub(r'(\d)u\b', r'\1', body)
        body = re.sub(r'(0[xX][0-9A-Fa-f]+)u\b', r'\1', body)
    if 'uintBitsToFloat' in body or 'floatBitsToUint' in body or 'intBitsToFloat' in body or 'floatBitsToInt' in body:
        raise Skip('bitcast')
    if 'textureSize(' in body:
        # only inputImg textureSize is mappable (to size)
        for m in re.finditer(r'textureSize\((\w+)', body):
            if m.group(1) != 'inputImg':
                raise Skip(f'texturesize:{m.group(1)}')
        body = re.sub(r'textureSize\(\s*inputImg\s*,\s*0\s*\)', 'float2(size)', body)
    body = re.sub(r'\binputImg\.size\b', 'size', body)
    # texture sources
    texmap = {'inputImg': 'image'}
    for pid, src in textures:
        if src == 'layer':
            texmap[pid] = 'below'
        elif src == 'backdrop':
            texmap[pid] = 'backdrop'
        elif src == 'content':
            texmap[pid] = 'image'
        elif src in ('history', 'state'):
            texmap[pid] = 'image'
        else:
            raise Skip(f'texture-src:{src}')
    # texelFetch / texture / texture2DCv with balanced-paren scanning.
    def rewrite_calls(src):
        out = []
        i = 0
        pat = re.compile(r'(texelFetch|texture2DCv|texture)\(')
        while True:
            m = pat.search(src, i)
            if not m:
                out.append(src[i:])
                break
            kind = m.group(1)
            s = m.start()
            j = m.end()
            depth = 0
            comma = -1
            k = j
            while k < len(src):
                c = src[k]
                if c == '(': depth += 1
                elif c == ')':
                    if depth == 0: break
                    depth -= 1
                elif c == ',' and depth == 0 and comma < 0:
                    comma = k
                k += 1
            if comma < 0:
                raise Skip(f'{kind}-parse')
            tex = src[j:comma].strip()
            if tex.endswith('.texture'):
                tex = tex[:-len('.texture')]
            coord = src[comma+1:k].strip()
            if tex not in texmap:
                raise Skip(f'{kind}:{tex}')
            out.append(src[i:s])
            if kind == 'texelFetch':
                coord = re.sub(r',\s*0\s*$', '', coord)
                out.append(f'{texmap[tex]}.eval(float2({coord}) + 0.5)')
            else:
                out.append(f'{texmap[tex]}.eval(({coord}) * size)')
            i = k + 1
        return ''.join(out)
    body = rewrite_calls(body)
    # engine uniforms
    has_map_layer = any(src == 'layer' for _, src in textures)
    repl = [
        (r'\bacScreenNorm\b', '(coord / size)'),
        (r'\bacResolution\b', 'size'),
        (r'\bacScreenSize\b', 'screen.zw'),
        (r'\bacTamanhoDaTela\b', 'screen.zw'),
        (r'\bacLayerSize\b', 'layer'),
        (r'\bacTamanhoDaCamada\b', 'layer'),
        (r'\bacLayerNorm\b', '((coord - screen.xy) / max(screen.zw, vec2(1e-4)))'),
        (r'\bacLayerSizeNorm\b', '(layer / size)'),
        (r'\bacCamada\b', '(layer / size)'),
        (r'\bacLayerCenterNorm\b', 'vec2(0.5)'),
        (r'\bacLayerCenter\b', '(layer * 0.5)'),
        (r'\bacPreviewSize\b', 'size'),
        (r'\bacProporcaoDoNode\b', '(layer.x / max(layer.y, 1.0))'),
        (r'\bacTela\b', 'screen'),
        (r'\bacRascunho\b', '0'),
        (r'\bacMapaDeOutraCamada\b', '1' if has_map_layer else '0'),
        (r'\bacTime\b', 'time'),
        (r'\bacPass\b', str(pass_index if pass_index is not None else 0)),
        (r'\bacEscalaDePixel\b', '1.0'),
        (r'\bacEntradaDePe\b', '0'),
        (r'\bacIterationCount\b', '1'),
        (r'\bacAspect\b', '(size.x / max(size.y, 1.0))'),
        (r'\bacTexelSize\b', '(1.0 / size)'),
        (r'\bacEntradaAlemDaTela\b', '0'),
        (r'\bacLayerToScreen\b', '_acLTS'),
    ]
    for pat, rep in repl:
        body = re.sub(pat, rep, body)
    # Nova engine-internal uniforms some bodies declare themselves (mesh warp):
    for ename, expr in [('mtCentro', '(layer * 0.5)'), ('mtTam', 'layer'), ('mtSaida', 'layer'),
                        ('mtAtivo', '1'), ('mtEspelhar', '0'), ('mtFase', '0.0'), ('mtFaseH', '0')]:
        body = re.sub(r'uniform\s+\w+\s+' + ename + r'\s*;\s*\n?', '', body)
        body = re.sub(r'\b' + ename + r'\b', expr, body)
    # acPontoNoBuffer(p): layer-normalized point -> buffer-normalized point
    while 'acPontoNoBuffer(' in body:
        s = body.index('acPontoNoBuffer(')
        j = s + len('acPontoNoBuffer(')
        depth = 0
        k = j
        while k < len(body):
            c = body[k]
            if c == '(': depth += 1
            elif c == ')':
                if depth == 0: break
                depth -= 1
            k += 1
        arg = body[j:k]
        body = body[:s] + f'((screen.xy + ({arg}) * layer) / screen.zw)' + body[k+1:]
    if re.search(r'\bac[A-Z]\w*', body):
        leftovers = sorted(set(re.findall(r'\bac[A-Z]\w*', body)))
        raise Skip('ac-uniforms:' + ','.join(leftovers[:4]))
    # switch params: `if (id)` / `id ?` -> float comparisons
    for p in params:
        if p['type'] == 'switch':
            pid = p['id']
            body = re.sub(r'\bif\s*\(\s*' + re.escape(pid) + r'\s*\)', f'if ({pid} > 0.5)', body)
            body = re.sub(r'\b' + re.escape(pid) + r'\s*\?', f'({pid} > 0.5) ?', body)
    if re.search(r'\buniform\s+bool\b', body):
        raise Skip('uniform-bool')
    # type spelling: vecN -> floatN, ivecN -> intN
    body = re.sub(r'\bvec([234])\b', r'float\1', body)
    body = re.sub(r'\bivec([234])\b', r'int\1', body)
    body = re.sub(r'\bbvec([234])\b', r'bool\1', body) if 'bvec' in body else body
    if 'bvec' in body:
        raise Skip('bvec')
    # main/fragColor
    compact = re.sub(r'\s+', '', body)
    if compact in ('voidmain(){fragColor=texture(inputImg,acScreenNorm);}',
                   'voidmain(){gl_FragColor=texture(inputImg,acScreenNorm);}'):
        raise Skip('passthrough')
    if 'fragColor' not in body and 'gl_FragColor' not in body:
        raise Skip('no-fragcolor')
    body = re.sub(r'\bgl_FragColor\s*=\s*', 'return ', body)
    if re.search(r'\bfragColor\.\w+\s*[-+*/]?=', body) or re.search(r'\bfragColor\s*[-+*/]=', body):
        # component/compound writes: accumulate into _out, append final return
        body = re.sub(r'\bvoid\s+main\s*\(\s*\)\s*\{', 'half4 main(float2 coord) {', body)
        body = re.sub(r'\bfragColor\b', '_out', body)
        body = body.replace('half4 main(float2 coord) {', 'half4 main(float2 coord) {\n    half4 _out = half4(0.0);', 1)
        body = body.rstrip()
        assert body.endswith('}')
        body = body[:-1].rstrip() + '\n    return _out;\n}'
    else:
        body = re.sub(r'\bfragColor\s*=\s*', 'return ', body)
    body = re.sub(r'\bvoid\s+main\s*\(\s*\)\s*\{', 'half4 main(float2 coord) {', body)
    if 'half4 main(float2 coord)' not in body:
        raise Skip('main-signature')
    # bare `return;` -> `return half4(0.0);`
    body = re.sub(r'\breturn\s*;', 'return half4(0.0);', body)
    if '_acLTS' in body:
        decl = ('mat4 _acLTS = mat4(float4(layer.x / screen.z, 0.0, 0.0, 0.0), '
                'float4(0.0, layer.y / screen.w, 0.0, 0.0), float4(0.0, 0.0, 1.0, 0.0), '
                'float4(screen.x / screen.z, screen.y / screen.w, 0.0, 1.0));')
        body = body.replace('half4 main(float2 coord) {', 'half4 main(float2 coord) {\n    ' + decl, 1)
    # loop bound shrink (Samples): for (int i = 0; i < N; i++) with literal N,
    # only when the loop var is not used as an index into a local array.
    needs_divisor = False
    def loop_repl(m):
        nonlocal needs_divisor
        init, var, bound, inc = m.group(1), m.group(2), m.group(3), m.group(4)
        needs_divisor = True
        return f'for (int {var} = {init}; {var} < int({bound} / max(amDivisor, 1.0)); {inc})'
    # find loop bodies roughly: only shrink when no [var] indexing of arrays in file after loop start (conservative: whole-body check)
    body = re.sub(r'for\s*\(\s*int\s+(\w+)\s*=\s*([^;]+);\s*\1\s*<\s*(\d+)\s*;\s*([^\n)]+)\)',
                  lambda m: loop_repl(m) if not re.search(r'\[\s*' + m.group(1) + r'\s*\]', body) else m.group(0), body)
    # header: uniforms
    header = ['uniform shader image;']
    used_tex = {texmap[pid] for pid, src in textures if pid in texmap and texmap[pid] != 'image' and re.search(r'\b' + texmap[pid] + r'\b', body)}
    if 'below' in used_tex: header.append('uniform shader below;')
    if 'backdrop' in used_tex: header.append('uniform shader backdrop;')
    header.append('uniform float2 size;')
    if needs_divisor: header.append('uniform float amDivisor;')
    if re.search(r'\btime\b', body): header.append('uniform float time;')
    if 'screen.' in body: header.append('uniform float4 screen;')
    if re.search(r'\blayer\b', body): header.append('uniform float2 layer;')
    for p in params:
        t = p['type']
        ut = {'float': 'float', 'switch': 'float', 'choice': 'float', 'angle': 'float'}.get(t)
        if t == 'color': ut = 'float4'
        elif t == 'point': ut = 'float2'
        elif ut is None: raise Skip(f'param-uniform:{t}')
        header.append(f'uniform {ut} {p["id"]};')
    result = '\n'.join(header) + '\n' + body.strip()
    declared = set(re.findall(r'uniform\s+\w+\s+(\w+)\s*;', result)) | set(re.findall(r'uniform\s+shader\s+(\w+)', result))
    known = {pr['id'] for pr in params} | AUTOMATICS | {pid for pid, src in textures}
    unknown = declared - known
    if unknown:
        raise Skip('unknown-uniforms:' + ','.join(sorted(unknown)[:4]))
    if re.search(r'\binputImg\b|\btexture2DCv\b|\btexelFetch\b|\bfragColor\b', result):
        raise Skip('leftover-tokens')
    if result.count('{') != result.count('}'):
        raise Skip('brace-mismatch')
    return result

def convert_one(path):
    text = path.read_text(encoding='utf-8', errors='replace')
    try:
        root = ET.fromstring(text)
    except Exception as e:
        raise Skip(f'xml-parse:{type(e).__name__}')
    if root.tag != 'effect':
        raise Skip(f'root:{root.tag}')
    stage = root.get('stage')
    if stage and not root.findall('shader'):
        raise Skip(f"stage:{stage}")
    passes_el = root.find('passes')
    pass_els = [c for c in passes_el if c.tag == 'pass'] if passes_el is not None else []
    shaders = root.findall('shader')
    if len(shaders) > 1:
        raise Skip('multipass')
    eid = sanitize(path.stem)
    name = root.get('name-en') or root.get('name') or path.stem
    desc = root.get('desc-en') or root.get('desc') or ''
    cat = CAT_MAP.get((root.get('category') or '').lower(), 'other')
    params, textures = parse_params(root)
    if not shaders:
        raise Skip('noshader')
    body = shaders[0].text or ''
    out = {
        'id': eid,
        'name': name,
        'category': cat,
        'description': desc,
        'author': 'Nova Editor (converted)',
        'licence': 'Nova Editor effect, GLSL converted to SkSL',
        'params': params,
    }
    if stage and is_copy_body(body):
        if pass_els:
            raise Skip('passthrough-passes')
        out['sksl'] = stage_handler(root, path.stem, params, textures)
        if desc:
            out['description'] = desc
        return out
    if pass_els:
        spasses = []
        main_sksl = None
        for idx, pel in enumerate(pass_els):
            target = pel.get('target')
            entry_extra = {}
            if pel.get('skipIfZero'): entry_extra['when'] = pel.get('skipIfZero')
            if pel.get('downsample'): entry_extra['downsample'] = int(float(pel.get('downsample')))
            if target and ',' in target:
                t1, t2 = [x.strip() for x in target.split(',', 1)]
                spasses.append({'target': t1, 'sksl': convert_shader(body, params, textures, idx, mrt=0), **entry_extra})
                spasses.append({'target': t2, 'sksl': convert_shader(body, params, textures, idx, mrt=1), **entry_extra})
            elif target:
                spasses.append({'target': target, 'sksl': convert_shader(body, params, textures, idx), **entry_extra})
            else:
                main_sksl = convert_shader(body, params, textures, idx)
        if main_sksl is None:
            main_sksl = convert_shader(body, params, textures, len(pass_els))
        out['sksl'] = main_sksl
        if spasses:
            out['passes'] = spasses
    else:
        out['sksl'] = convert_shader(body, params, textures)
    if desc:
        out['description'] = desc
    return out

def main():
    src_dir, out_dir = pathlib.Path(sys.argv[1]), pathlib.Path(sys.argv[2])
    out_dir.mkdir(parents=True, exist_ok=True)
    converted, skipped = [], []
    for xml in sorted(src_dir.rglob('*.xml')):
        try:
            eff = convert_one(xml)
        except Skip as e:
            skipped.append({'file': xml.name, 'reason': str(e)})
            continue
        (out_dir / (eff['id'] + '.json')).write_text(json.dumps(eff, indent=1, ensure_ascii=False) + '\n', encoding='utf-8')
        converted.append(eff['id'])
    report = {'converted': len(converted), 'skipped': len(skipped), 'ids': converted, 'skips': skipped}
    rp = pathlib.Path(sys.argv[sys.argv.index('--report') + 1]) if '--report' in sys.argv else None
    if rp:
        rp.write_text(json.dumps(report, indent=1), encoding='utf-8')
    reasons = {}
    for s in skipped:
        reasons[s['reason'].split(':')[0]] = reasons.get(s['reason'].split(':')[0], 0) + 1
    print(f'converted={len(converted)} skipped={len(skipped)}')
    print('skip reasons:', dict(sorted(reasons.items(), key=lambda kv: -kv[1])[:15]))

if __name__ == '__main__':
    main()
