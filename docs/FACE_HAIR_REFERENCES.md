# Face & hair guide references

`FaceGuide` / `FaceLandmarks` / `FaceReferences` (in
`shared/kotlin/app/absentmotion/ai/`) aim Eye Blink, Hair Flow and Split
into Parts. The proportions they score and derive from come from the public
references below — no single fixed template is trusted.

## Real faces — MediaPipe Face Landmarker (478 landmarks)

- Pipeline: face detection → face landmark model → blendshape model;
  478 3D landmarks per face, normalized `[0,1]` per axis.
  Source: <https://developers.google.com/mediapipe/solutions/vision/face_landmarker>
- Indices Schnitt uses: irises **468** (left) / **473** (right), forehead
  **10**, chin **152**, cheeks **234** / **454** (full-size map:
  <https://storage.googleapis.com/mediapipe-assets/documentation/mediapipe_face_landmark_fullsize.png>).
- Sane-face gate: irises inside the frame, eye spacing 3–55% of frame width,
  face width 8–95%, chin below forehead by ≥8% of frame height, eye line
  near-horizontal, eye centre near the cheek midpoint.

### Adult proportions the confidence score uses
- Interpupillary distance ≈ **43%** of bizygomatic (cheek-to-cheek) width.
- Eye line ≈ **50%** of hairline→chin height (the classical facial thirds:
  hairline–brow–nose-base–chin are roughly equal thirds, and the eyes sit
  near the middle third boundary).
- Hair guide: root at the crown just above the forehead landmark, tip one
  face-height below the chin, width ≈ 1.35 × face width.

## Anime / drawn faces — eye-pair reference

Drawn faces have no mesh, so the guide scores a symmetric dark eye pair in
the upper-middle frame and demands drawn-face evidence before believing it:

- **Tall eyes** (blob height > 1.25 × width) and/or a **hair mass** above the
  eye line (region darker or more saturated than the skin band below the
  eyes), measured over a band ±2.4 × eye-spacing around the eye centre.
- Profile picked by eye tallness (`FaceReferences.anime`):
  - *Tall/shoujo* (≥1.6): forehead 1.9 × spacing above the eye line, chin
    2.4 × below, hair width 4.8 × spacing, hair tip 1.3 face-heights below chin.
  - *Standard* (≥1.25): 1.7 / 2.9 / 4.4 / 1.15.
  - *Round/chibi* (<1.25): 1.5 / 2.0 / 5.2 / 0.9 — short chin, biggest hair.
- Skin model switches with kind: real faces use a YCbCr skin ellipse; anime
  skin is pale/flat (bright, low chroma, warm). Accessories (glasses) are
  only split out on real faces — drawn eyes belong to the Face part.

## Where the guides are applied

- **Eye Blink**: centre = eye midpoint, spacing = interpupillary distance,
  width 0.58 × spacing (real) / 0.85 × (anime), height 0.30 × / 0.80 ×.
- **Hair Flow**: root = crown point, tip = hair end (see profiles), width =
  measured hair-mass width when available, else the profile width.
- **Split into Parts**: the same guide subdivides the cutout matte into
  Hair / Face / Neck / Hands / Accessories / Topwear / Body.
- **Detect button** (effect properties): reruns detection on the selected
  layer's current frame and writes all of the above into the effect.

Detection samples the requested frame plus ±800 ms neighbours and keeps the
most confident guide; no confident face means no guide (defaults untouched).
