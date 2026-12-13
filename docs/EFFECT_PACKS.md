# Making effect packs for Schnitt

An effect pack is a `.json` file (one effect) or an `.abmfx` file (a ZIP of
`.json` files, one per effect). Import it from the effects library's Import
button or from Add → Media; working packs appear in the **Imported** tab.

## One effect (`.json`)

```json
{
  "id": "my-glow",
  "name": "My Glow",
  "category": "blur",
  "description": "What it does",
  "author": "your name",
  "version": 1,
  "params": [
    {"id": "radius", "label": "Radius", "type": "float", "default": 12, "min": 0, "max": 60, "step": 0.5}
  ],
  "sksl": "uniform shader image;\nuniform float radius;\nhalf4 main(float2 coord) { return image.eval(coord); }"
}
```

- `id` is a short key: lowercase letters, digits and single dashes, with one
  dot separating the creator part from the effect part only if you need it
  (for example `my-glow`).
- `category` is one of the editor's effect categories: `color`, `drawing`,
  `blur`, `distort`, `procedural`, `3d`, `move`, `repeat`, `key`, `opacity`,
  `text`, `other`.
- `params` (at most 32) become the effect's controls. `type` is one of
  `float`, `angle`, `point`, `wheel`, `color`, `switch`, `choice`, `text`.
  Every param `id` must also be a uniform name in `sksl` (or match the
  `shaderId` you give it).
- `sksl` is a Skia SkSL fragment shader: `uniform shader image;` plus your
  uniforms, ending in `half4 main(float2 coord)`. Up to about 64 KB.
- Optional: `passes` for multi-stage effects, each
  `{"target": "bufferName", "sksl": "..."}` (or a `blur` instead of `sksl`),
  `repeat` and `when` for stage conditions, and `images` for baked textures
  as `{ "name": "<base64 png>" }`, at most 8.

## A pack (`.abmfx`)

ZIP the `.json` files at the archive root (no folders) and name the file
`.abmfx`. Every effect in the pack is previewed then installed together.

## Alight Motion XML packs

An Alight Motion effect `.xml`, or a `.zip` containing effect XML files plus
their `textures/` or `resource/` images, imports through the same button and
appears in the **External** tab with its properties, keyframes and textures.

## Sharing

Reviewed community presets, projects and XML packs live in
[`docs/community/data`](community/data). The in-app Community shelf reads the
same index.
