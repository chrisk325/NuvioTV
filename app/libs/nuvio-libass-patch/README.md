# nuvio-libass patches

`nuvio-libass-release.aar` is a prebuilt library. These are classes rebuilt from its decompiled
bytecode with fixes, `AssTrack` from nuvio-libass v0.0.15 and the Overlay pipeline with its atlas in
native memory (`src-kt`), which `build.sh` compiles and swaps into the AAR's `classes.jar`, plus a
one-byte priority patch to two more classes (below). `build.sh` leaves everything else in the AAR,
including every `libasskt.so`, byte for byte as it is.

## Base AAR

The classes come from nuvio-libass `feature/cpu-blend-overlay` (8abf5d3) merged onto 3bada55,
which is why this AAR has `AssCpuBlendSurfaceView`, `replaceTrack` and `AssHandlerConfig.useCpuBlend`.
`AssFrameTimestamps.class` comes from nuvio-libass v0.0.14 (c9879b8: it loads `libasskt` before
`nativeInit`, so the GL thread no longer throws `UnsatisfiedLinkError`).

`libasskt.so` (all four ABIs) is built from nuvio-libass `main` at 3b1aab1 (v0.0.14) merged with
`feature/cpu-blend-overlay`, which merges without conflicts. NDK r29 (29.0.14206865), minSdk 21,
`c++_shared`, RelWithDebInfo, then stripped. So it has:

- **Laskco's libass fork** ([mpvNova-libass](https://github.com/Laskco/mpvNova-libass) 0.17.5-laskco-6dc26f5,
  in place of edde746's 0.18.4), in its performance mode (`LIBASS_EXPERIMENTAL_EDGES=1`). Upstream
  measured heavy typesetting at about half the time per frame on an armeabi-v7a TV.
- the `sans-serif` fontconfig fallback (Roboto, then Noto Sans, then Droid Sans; 34b11d6).
- the `nativeCpuBlend*` natives that `AssCpuBlendSurfaceView` needs, which upstream's v0.0.14 AAR lacks.

### libass 1a25d26 (from 6dc26f5): `native/build.sh` bumped, AAR not yet rebuilt

`native/build.sh` now builds the fork's head on 2026-12-21, 1a25d26
(1a25d26ea5d658aa73a7e3d4cda58b72fa87a5bc, `0.17.5-laskco-1a25d26`). The checked-in AAR still
carries 6dc26f5 until the script is run (NDK r29 from dl.google.com, meson wraps from
wrapdb.mesonbuild.com); then copy the AAR to NuvioMobile's `composeApp/libs/` too, as both apps
ship the same file. No public header or exported symbol changes, so the JNI code, `asskt.map` and
the app's `dlsym` lookups are unaffected. What the 20 commits bring:

- **b3f4c59** (#5) drains worker message buffers after every pool job. A worker that logged during
  an events job and was then given a vertical-blur or slice job hit the assertion in
  `ass_msg_buffer_begin` and aborted the process: a crash on heavy typesetting with warnings.
- **95ece5b** marks the ARMv7 VFP `lrint` inline asm volatile with an explicit memory output, so
  the compiler can't reorder or drop it (wrong rounding on armeabi-v7a boxes).
- **45ef4b4, 1f3c007, 9dc27ef**: oversized BorderStyle=3 opaque boxes are clipped to the frame and
  coalesced, and BorderStyle=1 bitmaps are clipped to rect clips and the visible area, so off-screen
  and clipped boxes and outlines are no longer rasterised whole.
- **upstream cd8fce7 and its series** (merged in 1a25d26): reusable per-render-context scratch
  memory for Gaussian and box blur and reused composite bitmap references, so heavy blurred frames
  allocate less; `ass_ilog2` shared and widened to `size_t`.
- **e8d515a** (upstream) rejects invalid video rectangles when rendering; **2e16911** is CoreText
  (Apple) only; **580dbad** only changes CI.

### libass 6dc26f5 (from 6a7c6c9)

The fork's commits from b41b1cd up to 6dc26f5 (its head on 2026-12-08); those between 6a7c6c9 and
b41b1cd only change its README. Built with `native/build.sh` (submodule at
6dc26f5d55be50c23ad2fac714b3cff865a1e922, NDK r29), for arm64-v8a and armeabi-v7a; x86 and x86_64
(emulators) keep the 6a7c6c9 build. nuvio-libass has no release for it.

- **b41b1cd** fixes a crash in the shaper when `bidi_brackets` is toggled (the btypes array now
  always grows).
- **Render**: guards giant clipped blurs against moving clips, drops duplicate preflight work,
  serial event scans and `getenv` polling, culls off-screen events in exact mode, fuses change
  detection into concatenation and pools image nodes, snaps blurred glow layers and borders in
  performance mode while keeping sharp text bit-exact with exact mode (no typesetting wiggle).
- **Memory**: right-sized power-of-two cache hash tables that shrink when idle, bulk hashing of
  plain cache keys, a 24 MB outline cache cap, stale entries trimmed after 96 frames above a warm
  floor (1080p active ceiling 192 MB), worker scratch caps, zero-copy FreeType/HarfBuzz loading of
  embedded fonts and lazy face opening, cached vector clip outlines and a fix to a `set_fonts` leak.
- **ARM**: NEON blur (fused vertical boundary passes, symmetric-tap kernels, no Q-register spills
  on ARMv7), rasterizer, blend and transform paths, and an ARMv7 aligned-allocation fix.
- **Parsing and shaping**: faster tag scanning, HarfBuzz/FriBidi fast paths for ASCII and
  left-to-right text, and a 64-event time index.
- **Fixes**: an ASan use-after-free in track teardown and an FT_Face leak, and the non-threaded,
  C99/MSVC and TCC builds.

Checked on an x86_64 host build with ASan and UBSan: `checkasm` (91 tests: C against x86 asm for
blur, rasterizer and blend) passes, and a test track with blur, clips, vector drawings, moves,
transforms, karaoke, fades and mixed bidi renders without sanitizer reports in exact, performance
and ultra modes with 1 and 4 threads. The NEON code was not run (no ARM device or emulator).

### libass 6a7c6c9 (from 0e8b5ee)

Two fork commits, built the same way (`scripts/libass/build-android.sh`, submodule at
6a7c6c98d713cdd07a8b5efdfc08c67b1c7d2841, NDK r29), with `LIBASS_VERSION "0.17.5-laskco-6a7c6c9"` and
`LIBASS_SHA256 "8fcb560d5893a1ba6d1c4cde942554e0593c286cec3f718ac6c05082099104dd"`. nuvio-libass has
no release for it yet. The commit after it, 2598476, only changes the fork's README.

- **6a7c6c9** trims the bitmap, composite and outline caches by age, not only by size: an entry no
  frame has used for 120 frames (about 5 s at 24 fps) goes once its cache is above a warm floor
  (16 MB of bitmaps, 8 MB of composites, 2048 outlines, divided among the render threads).
- **5583460**, its parent, caches transparent stretches of events and the shadowless base of blurred
  shadowed composites, so a shadow that moves reuses it; tightens vector-clipped composites; and, in
  performance mode, skips images at 1/255 alpha (the last frame of a fade).

Measured as for 0e8b5ee below, plus a 2-minute episode-style track (karaoke that fades in from
transparent, static signs with shadows and fades that recur, dialogue, a frame-by-frame burst):

| Track | Resident memory (performance mode, 4 threads) | CPU instructions, performance / exact |
| --- | --- | ---: |
| episode | peak 76 -> 47 MB, at the end 76 -> 44 MB | -8.6% / -8.1% |
| mix | peak 245 -> 216 MB, after the heavy part 197 -> 173 MB | +2.5% / +5.3% |
| karaoke | | +4.5% / +4.3% |
| signs | | +1.2% / +1.0% |

The extra work on the generated FX tracks, where every frame is new, is mostly 5583460 copying
composites from their shadowless base, which pays off only when the base is reused; 6a7c6c9's own
cost is re-rendering what it evicted, 0.4% to 1.1%. Exact mode renders every frame bit for bit as
0e8b5ee did, on the host and in the arm64 and armeabi-v7a packages under qemu. In performance mode
the frames that change are the last frames of fades and the first frame of some transforms; on
the karaoke and episode tracks no pixel moves by more than 9/255. The upstream regression, fuzz
and checkasm tests, and the four tracks with 4 threads in modes 0, 1 and 2, pass under ASan and
UBSan. JNI exports, linked libraries and page alignment are unchanged.

### libass 0e8b5ee (from b620927)

The fork's four commits after b620927 (fd53bbe, 95f8e7b, ead772d, 0e8b5ee) add exact-mode shaping
and font caches, a cache of pre-simplified outlines for performance mode, a moving vector-clip guard,
and faster vector clips and small blurs. nuvio-libass has no `libass-0.17.5-laskco-0e8b5ee` release
yet, so the package was built locally with its `scripts/libass/build-android.sh` (submodule at
0e8b5ee, same pinned wraps, NDK r29) and `libasskt.so` from the same merge as before, with
`LIBASS_VERSION "0.17.5-laskco-0e8b5ee"` and
`LIBASS_SHA256 "dd19a2eaf23965495f92c1b5da5b843fa4a9e7c3fde6feb18946a6853ef23943"`. Rebuilding
b620927 the same way reproduces the previous `libasskt.so` byte for byte apart from its build ID.
The JNI exports are unchanged, so `classes.jar` and the patches below are untouched.

Measured with the fork's `profile/fle-bench.c` on generated heavy typesetting (karaoke FX with
layered blurs and frame-by-frame particles; signs with vector, moving and animated clips and large
blurred shapes; both mixed), single-threaded, in CPU instructions (valgrind), with the new vector-clip
scan's NEON path ported to SSE2 so the x86 host does the work ARM does:

| Track | Performance mode | Exact mode |
| --- | ---: | ---: |
| karaoke | -19.2% | -13.0% |
| signs | -9.4% | -11.5% |
| mix | -14.5% | -12.4% |

Exact mode renders every frame bit for bit as b620927 did, on the host and in the arm64 package
under qemu. Performance mode moves some edge antialiasing by a step (0.5% of pixels on the signs
track, not visible at 4x zoom). Peak memory is within -1% to +9%. The upstream regression, fuzz and
checkasm tests, and the three tracks with 4 threads in modes 0, 1 and 2, pass under ASan and UBSan.
On x86 and x86_64 (no NEON) the vector-clip scan runs bytewise, so tracks heavy in vector clips can
cost those ABIs more than before.

The fork has no `ass_set_threads`. It runs its own event threads, at most 4 and never more than the
cores, and only on expensive frames, so the app no longer sets libass's thread count. The worker
priority patch below still applies: the fork's threads are pthreads started from the rendering
worker, and they take its priority.

## `AssTrack` (nuvio-libass v0.0.15)

`src-kt/com/nuvio/tv/libass/AssTrack.kt` is nuvio-libass's own at 07a38cd ("feed queued dialogue to
libass whenever the lock is free"), the fix in NuvioTV upstream's v0.0.15 bump (NuvioMedia/NuvioTV
#4871). The extractor queues every ASS track's dialogue for libass, and only the rendered track's
queue was drained, before each render. Every other ASS track kept its lines on the Java heap for
the whole playback (a seek back queued them again): upstream measured the heap at 120 MB growing to
386 MB in seven minutes on a file with 19 ASS tracks, and garbage collection took the CPU the loader
needs, so the stream stopped buffering ahead until subtitles were turned off. `enqueueChunk` now
feeds the queue to libass when `tryLock` gets the libass lock; it never waits for a render.

The AAR's `AssTrack` is unchanged from 3bada55 up to that commit, so the fix is the only change.
`build.sh` compiles the file with Gradle's Kotlin compiler (2.0.21 here) for JVM 17, as the AAR is,
with module name `nuvio-libass_release` so its internal members keep the AAR's names, and swaps in
`AssTrack.class` only: its members are the AAR's, and its code differs only in `enqueueChunk` and
in local variable slots. `AssTrack$Companion` and `AssTrack$PendingChunk` stay as they are.

The rest of v0.0.15 is already here: libass 2598476 is 6a7c6c9 with only its README changed, and
v0.0.15 starts the Overlay and Video Effect workers at nice 2 where this AAR starts libass's at
nice 5 (Video Effect stays at the default: see "Worker priority"). v0.0.15's AAR has no CPU Blend,
so it doesn't replace this one.

## Overlay atlas in native memory (`AssSubtitleAtlasPipeline.kt`, `AtlasMemory`)

The Overlay pipeline's atlas buffers were `ByteBuffer.allocateDirect`, which ART keeps on the Java
heap: three slots (two on low-RAM devices) of one 16 MB page each as soon as subtitles render, each
growing to four pages on dense typesetting, so up to 192 MB, never given back while subtitles were
on, plus 3 MB of vertices a slot. Media3's buffer comes from the same heap and is sized from it (85%
of a large heap with ExoPlayer Native Memory off), so on heavy typesetting the two did not fit,
garbage collection ran without end and the stream stopped buffering ahead. Turning subtitles off
removed the overlay and freed the atlas, which is why buffering then came back at once.

`src-kt/.../AssSubtitleAtlasPipeline.kt` is the AAR's own (nuvio-libass 3bada55), changed in three
places:

- `acquireSlots` takes each slot's atlas, at its full four pages, and its vertex buffer from
  `AtlasMemory`: anonymous mappings made by the app's `libnuvio_ass_gpu`
  (`app/src/main/cpp/subtitles/atlas_memory.c`), outside the Java heap, zero-filled and backed by
  memory only where libass writes. A slot never reallocates; libass packs into the pages it needs.
  Without the native library the slot gets one Java heap page that grows, as before.
- After each render, `AtlasPayload.noteRender` counts renders that fit in one page; after 240 in a
  row (4 to 10 s of frames) it hands the memory of the slot's other pages back (`MADV_DONTNEED`).
  That runs on the libass thread right after a render into the slot, whose frame then uses one page,
  so nothing shown is in those pages; they read as zeros until written.
- `AssAtlasPipeline.releaseAndWait` joins both threads and then gives the buffers back to
  `AtlasMemory`'s pool, all pages handed back, for the next playback. Mappings are never unmapped, so
  a late read of a given-back buffer sees zeros instead of faulting, and their address space stays
  bounded by the slots in use at once. A thread still running after its release timed out keeps its
  buffers; they are then never reused.

`build.sh` swaps in `AssAtlasPipeline`, `AtlasLibassThread` and `AtlasPayload` and adds
`AssAtlasPipeline$Companion` and `AtlasMemory`. Compiled from the unchanged file, every class of it
matches the AAR's but `AtlasLibassThread`, whose `bipush -4` the priority patch makes 5; the changed
classes differ from it only in the code above.

## Overlay on low-end boxes (`AtlasGlThread`, `AssAtlasPipeline`)

Two more changes to `AssSubtitleAtlasPipeline.kt`. Neither changes a pixel that shows:

- **No swap for content already on screen.** libass renders every video frame, and when it
  reports no change, or nothing shows again, the libass thread hands the GL thread the same slot
  with the same `contentSeq`. The GL thread still cleared the window, drew every quad, waited for
  the frame's vsync and swapped an identical full-screen RGBA buffer, at the video's frame rate,
  for the whole time a line stayed up and between lines. Now it returns at once when the payload
  and its `contentSeq` are the ones it swapped last: SurfaceFlinger keeps showing that buffer.
  Each write into a slot's buffers takes a new `contentSeq`, so the same pair is the same pixels.
  A new surface size (whose cleared buffer replaces what showed) or a failed swap makes the next
  payload draw again, and with a `preSwapProbe` set every pinned swap still happens. On a static
  line this takes the GPU, the compositor and the GL thread's vsync waits from 24-60 swaps a
  second to none.
- **Smaller atlas pages below 5 GB of RAM.** A page texture is allocated whole on the GPU, which
  on TV boxes is system memory. With `isLowRamDevice`, or under 5 GB of RAM (`MemTotal` in
  `/proc/meminfo`, which `ActivityManager.MemoryInfo.totalMem` also reports; boxes sold as 4 GB
  or less), a 1080p surface's pages are 2048×4096 (8 MB, the fallback size) instead of
  2048×8192. A denser frame spills into further pages exactly as before, so nothing is dropped.
  Pages never have fewer than 4096 rows. When RAM can't be read, pages stay full size. The dims
  are logged once (`AssAtlasPipeline`, `atlas dims ... smallPages=`).
  Only the page size follows the 5 GB line: three slots and render-ahead stay on below it (they
  are off only with `isLowRamDevice`, as before). Their buffers are in native memory, backed only
  where libass writes, and render-ahead is what turns a heavy frame into one that is ready when
  its video frame shows.

`build.sh` now also swaps in `AtlasGlThread`. Compiled from the unchanged file it matches the
AAR's but for one local variable slot, and it keeps `THREAD_PRIORITY_DISPLAY` (it only draws).

## Overlay on weak GPUs (`AtlasRenderer`, `AtlasGlThread`, `AssAtlasPipeline`)

`AtlasRenderer` (the Overlay's GL side) is now patched too. Nothing a viewer sees changes: the
new shaders were checked against the old ones (WebGL, SwiftShader) on 40 overlapping blended quads
in atlas and composite mode, in both the highp and the mediump branch, with every pixel identical.

- **Two sets of page textures.** Each changed frame used to `glTexSubImage2D` into the same 8-16 MB
  page texture the previous frame may still be drawing from. Mali drivers then copy the whole
  texture (resource ghosting); Adreno and PowerVR wait for the GPU, which holds up the swap.
  Uploads now alternate between two sets, so each goes to the set the frame on screen did not
  draw from. A reused upload (same payload and `contentSeq`) draws from the set it went to. The
  second set's pages are allocated on first use, so this costs one more page of GPU memory
  (8 MB at 1080p below 5 GB of RAM). `isLowRamDevice` keeps one set.
- **Fewer instructions per pixel.** The color is premultiplied once per vertex
  (`v_Color = (rgb·a, a)`; it is constant across a quad), so the atlas fragment shader is one
  texture read and one multiply, giving `(rgb·a·t, a·t)` as before. RGBA composite frames
  (`MODE_COMPOSITE`) get their own program instead of every pixel computing both results and
  `mix`ing them. On fill-bound GPUs (Mali-400/450/G31) this runs for every pixel of every
  overlapping blurred layer. Attribute locations are bound before linking, so both programs share them.
- **highp texture coordinates.** Where the fragment shader has highp (`GL_FRAGMENT_PRECISION_HIGH`),
  `v_TexCoord` is highp. At mediump (fp16 on most GPUs) a coordinate near the bottom of a 4096-
  or 8192-row page is off by 2-4 rows, which with linear filtering blurs glyph edges and bleeds
  neighbouring atlas cells into each other. GPUs without highp in fragment shaders (Mali-400)
  keep mediump.
- Dithering is off (on an 8-bit buffer it does nothing at best and adds noise to soft edges at
  worst), and a frame clears its color buffer only.
- **No upload for a payload already discarded.** A payload whose renderer state is already stale,
  or an unpinned one a newer ready request superseded, was uploaded and drawn before the
  post-wait checks dropped it (seeks, style changes). It is now dropped first. The checks after
  the wait stay.
- **Render-ahead on low-RAM devices.** With `AtlasMemory`'s native buffers (resident only where
  libass writes, handed back after a heavy scene), `isLowRamDevice` boxes keep three slots and
  render-ahead too: they are the weakest boxes, the ones that need a heavy frame rendered before
  its video frame shows. Without the native library they stay at two slots with render-ahead off.

Two fallbacks keep subtitles showing on unusual drivers. If the highp shaders fail to compile or
link, the renderer uses plain mediump ones, the previous precision. If the GPU reports
`GL_OUT_OF_MEMORY` for a page of the second texture set, that set is deleted and the renderer keeps
to one set; the frame's remaining pages go to set 0, and its next redraw uploads every page again.

## libass's caches across playbacks (app side, `LibassCaches`)

`nativeAssRenderInit` writes its fontconfig setup to `$TMPDIR/fonts.conf` (the system font dirs and
the `sans-serif` fallback) with the font cache in `$TMPDIR/fontconfig`, falling back to
`/data/local/tmp` when `TMPDIR` is unset. An app can't write there, so on Android releases that
don't set `TMPDIR` (older TV boxes) the config was never written: fontconfig used its built-in
config, without the `sans-serif` alias, and an unwritable cache dir, and every playback scanned
every system font before its first subtitle. `NuvioApplication` now calls
`LibassCaches.ensureTempDir` first in `onCreate`, which points `TMPDIR` at the cache dir when it's
unset or unwritable, so the cache persists across playbacks and launches. `warmUpInBackground`
builds it once, 6 s after start at background priority, when no cache file is there yet.

`LibassCaches.handlerConfig` gives `AssHandlerConfig` libass cache limits by RAM: 64 MB of bitmaps
on `isLowRamDevice` or under 1.5 GB, the library's 128 MB under 3 GB (and when RAM is unknown),
192 MB with 20000 glyphs under 5 GB, and 256 MB above.

`build.sh` now also swaps in `AtlasRenderer` and adds `AtlasRenderer$Program` and
`AtlasRenderer$Companion`. It now puts the freshly compiled Java patches before the AAR on the
Kotlin classpath, so the Kotlin code sees `AtlasMemory.isAvailable`. `KEEP_WORK=<dir>` keeps the
build's work directory for inspection.

## `AssCpuBlendSurfaceView` (Overlay (CPU Blend))

Same public API and the same `AssRender.nativeCpuBlend*` natives. The patched class fixes four things:

- **Double delay.** `AssHandler` already gives `videoFrameCallback` the subtitle time, with the
  subtitle delay, audio delay and calibration applied. The view applied the subtitle and audio
  delays a second time, so a delay you set moved subtitles twice as far.
- **Forced redraw at time 0.** `invalidateSubtitles()` with no new frame rendered time 0, so a layout
  or style change while paused showed the file's first subtitle, or none. It now shows the last frame's moment.
- **Render scale ignored.** Window buffers were full size while libass renders at
  `surface × renderScale`, so below 1:1 the subtitles were small in the top-left corner. Buffers are
  now libass's frame size, and the compositor scales them to the view.
- **Frame size not pinned.** `AssHandler.setOverlaySurfaceSize` returns early when the size matches
  its cache, and `onSurfaceSizeChanged` from the video surface changes that cache without telling the
  renderer. So libass could lay out on the video surface's size and put subtitles off the video. The
  view now pins libass's frame to its buffers and its storage to the video, as the atlas overlay
  pins its frame. It re-pins only when `AssRender.stateGeneration` moves.

The worker also starts at nice 5, below the stream's loader, not `THREAD_PRIORITY_DISPLAY`: see below.

## Worker priority (`AtlasLibassThread`, `AssVideoEffectAsyncProgram`)

libass's render threads start from the worker that renders and take that worker's priority. At
`THREAD_PRIORITY_DISPLAY` they took the CPU the stream's loader needs, and heavy .ass tracks made
playback buffer. At the loader's own priority (the default, 0) the buffer still stopped growing on
heavy openings, in Overlay as in the paced CPU and GPU Blend: libass renders on the worker and up to
three threads it starts (four in all, never more than the cores), which outnumber the loader.

So the workers that only render subtitles start at nice 5, below the loader and above
`THREAD_PRIORITY_BACKGROUND` (10), from which Android also moves a thread to the background
scheduling group. With the cores free libass still gets all of them; under load subtitles come out
late rather than the stream running dry. `patch_aar.py` gives the `bipush` before `AssLibassThread`'s
(Overlay) `new HandlerThread` the operand 5, an instruction of the same length, so nothing else in
the class moves; `AssCpuBlendSurfaceView` (CPU Blend) starts its worker at 5, and the app's own GPU
Blend worker starts at `LibassWorker.PRIORITY`, the same 5.

`AssRenderGL` (Video Effect) gets `bipush 0`, the default: the video's frame processing thread waits
for the libass lock while `AssRenderGL` renders (`AssRender.hasTrack`), so below the default it would
hold up the video. `AssSurfaceGlThread` keeps the display priority: it only draws, and never runs
libass.

## Optimised `libasskt.so` (arm64-v8a, armeabi-v7a; `native/`)

`native/build.sh` rebuilds `libasskt.so` from the same sources as above (nuvio-libass 3b1aab1 merged
with 8abf5d3, libass 6a7c6c9, NDK r29, API 21) for the two ABIs TV boxes run, and puts them into the
AAR. x86 and x86_64 (emulators) keep the AAR's own. Built the AAR's way, the same sources reproduce
the shipped library byte for byte apart from its build ID, which checks the toolchain. The rebuild changes only how it is compiled and linked:

- libass and its dependencies with ThinLTO (`-Db_lto=true -Db_lto_mode=thin`), and libass, its
  dependencies and the JNI code with `-O3 -mtune=cortex-a53 -fno-semantic-interposition` (the JNI
  code was `-O2`). `-mtune` changes instruction scheduling for the in-order Cortex-A53/A55 most TV
  boxes have, not the instruction set.
- `native/asskt.map` exports only `Java_*` and libass's `ass_*` API, which the app's GPU Blend looks
  up with `dlsym`. FreeType, HarfBuzz, Fontconfig, Expat, FriBidi and libunibreak are no longer
  exported (1,250 symbols down to 280), and `-Bsymbolic` binds the library's own calls locally.

| | arm64-v8a | armeabi-v7a |
| --- | --- | --- |
| Size | 3,075,488 → 2,968,928 | 2,874,960 → 2,642,128 |
| Symbol relocations at load | 688 → 147 | 721 → 153 |
| Dynamic symbols | 1,403 → 424 | 1,436 → 458 |

Checked with the fork's `profile/fle-bench.c`, built static for each ABI against the old and the new
libass and run under qemu-user, on three generated 20 s tracks at 1080p (dialogue with CJK, karaoke
with per-syllable transforms and particles, signs with clips, rotations, big blurs and per-frame
lines). In performance mode (`LIBASS_EXPERIMENTAL_EDGES=1`, as the app sets it), with 1 and 4 render
threads, every frame's images (bitmaps, positions, colours) hash identically on both ABIs.

Rendering time under qemu didn't move (single-threaded, best of 5: -0.3% to +2.8%, within its
noise). The hot paths were already `-O3`, and on arm64 they are libass's NEON assembly. qemu can't
show `-mtune`'s scheduling; on an in-order A53 it is worth a few percent at most. The certain gains
are a smaller library and less work when it loads.

`native/build.sh` needs NDK r29 in `ANDROID_NDK_HOME`, meson, ninja, cmake and gperf. Without gperf,
Fontconfig builds a host gperf whose archive the fork's script combines into `libass.a`, and the
Android link fails.

## Rebuilding

```
app/libs/nuvio-libass-patch/build.sh
```

It needs a JDK 17+, Gradle's Kotlin compiler and an Android SDK platform's `android.jar` (see the
script's header for how it finds them). Running it again changes nothing.

If a new nuvio-libass AAR comes in, check its `AssCpuBlendSurfaceView`, `AssTrack` and
`AssSubtitleAtlasPipeline.kt` before running this script: the patch replaces those classes whole. The priority patch fails rather than guess if a worker's
`new HandlerThread(name, priority)` can't be found once.
