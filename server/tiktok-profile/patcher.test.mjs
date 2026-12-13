// Regression test for the OBX patcher port: the committed clip is patched and
// compared byte for byte with the output of the reference implementation
// (tiktok-lossless-upload, MIT). Run with: node --test patcher.test.mjs
import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { patchMp4 } from "./patcher.js";

const REFERENCE_COMMENT = "Patched by https://git.buwryy.net/buwryy/tiktok-lossless-upload";
const clip = readFileSync(new URL("./test/clip.mp4", import.meta.url));
const expected = readFileSync(new URL("./test/clip.patched.mp4", import.meta.url));

test("OBX output matches the reference implementation byte for byte", () => {
  const out = patchMp4(new Uint8Array(clip), REFERENCE_COMMENT);
  assert.deepEqual(Buffer.from(out), expected);
});

test("a comment is written into the movie metadata", () => {
  const out = Buffer.from(patchMp4(new Uint8Array(clip), "hello"));
  assert.ok(out.includes(Buffer.from("hello")));
});

test("fragmented input is refused instead of corrupted", () => {
  const broken = Buffer.from(clip);
  broken.write("moof", 4, "latin1");
  assert.throws(() => patchMp4(new Uint8Array(broken)));
});
