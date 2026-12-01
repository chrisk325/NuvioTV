// The Overlay (GPU Blend) render mode: the AssHandler's libass renders the moments of video frames the
// extractor has read, ahead of the player, into a queue: each moment's images become a picture of masks
// copied into a store (libass keeps its own only until it renders again), and an unchanged moment shares
// the picture before it. As each video frame shows, the showing thread takes its moment, rendered ahead
// or asked for then, and the GPU blends its masks over each other as tinted quads into a surface of its
// own, which the compositor lays over the video as a single layer. Each buffer carries the time its video
// frame shows at, so both show together. Where GL can't start, the masks are blended on the CPU into the
// window's buffers instead, as the CPU Blend mode does. This is AIOStreams' ExoPlayer libass overlay.
//
// Two threads share a handle: the rendering thread, which uses libass under the AssHandler's lock and
// queues moments, and the showing thread, which owns the window and its EGL context and takes them.

#include <dlfcn.h>
#include <errno.h>
#include <jni.h>
#include <limits.h>
#include <pthread.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <GLES2/gl2.h>
#include <android/log.h>
#include <android/native_window.h>
#include <android/native_window_jni.h>
#include "../ass/ass.h"
#include "blend.h"
#include "gl_masks.h"
#include "masks.h"

#define TAG "AssGpuBlend"

// libass as nuvio-libass carries it, loaded by its Ass class before any renderer exists.
static __typeof__(ass_render_frame) *render_frame;
static __typeof__(ass_set_frame_size) *set_frame_size;
static __typeof__(ass_set_storage_size) *set_storage_size;
static __typeof__(ass_set_fonts) *set_fonts;

static int load_libass(void) {
    if (render_frame) return 1;
    void *library = dlopen("libasskt.so", RTLD_NOW);
    if (!library) return 0;
    set_frame_size = (__typeof__(ass_set_frame_size) *) dlsym(library, "ass_set_frame_size");
    set_storage_size = (__typeof__(ass_set_storage_size) *) dlsym(library, "ass_set_storage_size");
    set_fonts = (__typeof__(ass_set_fonts) *) dlsym(library, "ass_set_fonts");
    if (!set_frame_size || !set_storage_size) return 0;
    render_frame = (__typeof__(ass_render_frame) *) dlsym(library, "ass_render_frame");
    return render_frame != NULL;
}

typedef struct {
    long long time_ms;
    Picture *picture;
} Moment;

#define QUEUE_SIZE 128

// How long moments before the one showing are kept for a fallback, in milliseconds.
#define FALLBACK_KEEP_MS 500

typedef struct {
    // The rendering thread's.
    Picture *last;              // what it rendered last, which an unchanged moment shares
    const ASS_Track *events_track;  // the track whose new events it looks for, and how many it had
    int events_seen;

    // The showing thread's.
    ANativeWindow *window;
    int width;
    int height;
    int small;          // a device short of memory: a smaller atlas, fewer masks kept
    MaskStore *masks;
    Picture *shown;     // shared with the rendering thread under the lock, which `take` changes it under
    // What the picture holds images on, which the next one has to clear.
    ARect drawn;
    int must_draw;      // a new window, which has nothing on it yet
    ANativeWindow_Buffer buffer;

    EGLDisplay display;
    EGLContext context;
    EGLSurface surface;
    PFNEGLPRESENTATIONTIMEANDROIDPROC presentation_time;
    GlMasks *masks_gl;

    // Shared, under the lock: the moments rendered ahead, oldest first.
    pthread_mutex_t lock;
    pthread_cond_t queued;
    Moment queue[QUEUE_SIZE];
    int first;
    int count;
} Surface;

// Under the lock.
static void release_picture(Surface *surface, Picture *picture) {
    if (!picture || --picture->refs) return;
    masks_release(surface->masks, picture);
}

// Under the lock: drops the queued moments from `time_ms` on.
static void drop_from(Surface *surface, long long time_ms) {
    while (surface->count) {
        Moment *last = &surface->queue[(surface->first + surface->count - 1) % QUEUE_SIZE];
        if (last->time_ms < time_ms) break;
        release_picture(surface, last->picture);
        surface->count--;
    }
}

static int empty(const ARect *rect) { return rect->right <= rect->left || rect->bottom <= rect->top; }

static void include(ARect *rect, int left, int top, int right, int bottom) {
    if (empty(rect)) {
        *rect = (ARect) {left, top, right, bottom};
        return;
    }
    if (left < rect->left) rect->left = left;
    if (top < rect->top) rect->top = top;
    if (right > rect->right) rect->right = right;
    if (bottom > rect->bottom) rect->bottom = bottom;
}

static void stop_gl(Surface *surface) {
    if (surface->display == EGL_NO_DISPLAY) return;
    if (surface->context != EGL_NO_CONTEXT && eglGetCurrentContext() == surface->context) {
        gl_masks_free(surface->masks_gl);
    }
    eglMakeCurrent(surface->display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
    if (surface->surface != EGL_NO_SURFACE) eglDestroySurface(surface->display, surface->surface);
    if (surface->context != EGL_NO_CONTEXT) eglDestroyContext(surface->display, surface->context);
    // The display stays initialised, as the app's own drawing uses it.
    surface->display = EGL_NO_DISPLAY;
    surface->surface = EGL_NO_SURFACE;
    surface->context = EGL_NO_CONTEXT;
    surface->presentation_time = NULL;
    surface->masks_gl = NULL;
}

static int start_gl(Surface *surface, int width, int height) {
    EGLDisplay display = eglGetDisplay(EGL_DEFAULT_DISPLAY);
    if (display == EGL_NO_DISPLAY || !eglInitialize(display, NULL, NULL)) return 0;
    surface->display = display;
    const EGLint attributes[] = {
        EGL_RENDERABLE_TYPE, EGL_OPENGL_ES2_BIT, EGL_SURFACE_TYPE, EGL_WINDOW_BIT,
        EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8, EGL_ALPHA_SIZE, 8, EGL_NONE,
    };
    const EGLint version[] = {EGL_CONTEXT_CLIENT_VERSION, 2, EGL_NONE};
    EGLConfig config;
    EGLint configs = 0;
    if (!eglChooseConfig(display, attributes, &config, 1, &configs) || configs < 1) return stop_gl(surface), 0;
    surface->context = eglCreateContext(display, config, EGL_NO_CONTEXT, version);
    if (surface->context == EGL_NO_CONTEXT) return stop_gl(surface), 0;
    ANativeWindow_setBuffersGeometry(surface->window, width, height, WINDOW_FORMAT_RGBA_8888);
    surface->surface = eglCreateWindowSurface(display, config, surface->window, NULL);
    if (surface->surface == EGL_NO_SURFACE ||
        !eglMakeCurrent(display, surface->surface, surface->surface, surface->context)) {
        return stop_gl(surface), 0;
    }
    const char *extensions = eglQueryString(display, EGL_EXTENSIONS);
    if (extensions && strstr(extensions, "EGL_ANDROID_presentation_time")) {
        surface->presentation_time = (PFNEGLPRESENTATIONTIMEANDROIDPROC) eglGetProcAddress("eglPresentationTimeANDROID");
    }
    glDisable(GL_DITHER);
    surface->masks_gl = gl_masks_new(surface->masks, surface->small);
    if (!surface->masks_gl || glGetError() != GL_NO_ERROR) return stop_gl(surface), 0;
    return 1;
}

#define METHOD(name) Java_com_nuvio_tv_core_player_libass_AssGpuBlendNative_##name

// Zero when nuvio-libass's libass can't be found.
JNIEXPORT jlong JNICALL METHOD(create)(JNIEnv *env, jclass clazz, jboolean small) {
    if (!load_libass()) return 0;
    Surface *surface = calloc(1, sizeof(Surface));
    if (!surface) return 0;
    surface->masks = masks_new();
    if (!surface->masks) {
        free(surface);
        return 0;
    }
    surface->small = small;
    pthread_mutex_init(&surface->lock, NULL);
    pthread_cond_init(&surface->queued, NULL);
    surface->display = EGL_NO_DISPLAY;
    surface->context = EGL_NO_CONTEXT;
    surface->surface = EGL_NO_SURFACE;
    return (jlong) surface;
}

// The window to draw into, `width` by `height` buffers as libass's frame is; null to let go of it.
// False when the GPU can't draw into it, and the CPU blends the masks into its buffers instead.
JNIEXPORT jboolean JNICALL METHOD(setWindow)(
        JNIEnv *env, jclass clazz, jlong handle, jobject view, jint width, jint height) {
    Surface *surface = (Surface *) handle;
    stop_gl(surface);
    if (surface->window) ANativeWindow_release(surface->window);
    surface->window = view ? ANativeWindow_fromSurface(env, view) : NULL;
    surface->drawn = (ARect) {0, 0, 0, 0};
    if (!surface->window) return JNI_FALSE;
    surface->width = width;
    surface->height = height;
    surface->must_draw = 1;
    if (start_gl(surface, width, height)) return JNI_TRUE;
    __android_log_print(ANDROID_LOG_WARN, TAG, "no GL for subtitles: blending them on the CPU");
    ANativeWindow_setBuffersGeometry(surface->window, width, height, WINDOW_FORMAT_RGBA_8888);
    return JNI_FALSE;
}

// Without GL: blends into the window's next buffer, clearing only what changed.
static int draw_window(Surface *surface, const Picture *picture, ARect next) {
    ARect dirty = surface->drawn;
    if (!empty(&next)) include(&dirty, next.left, next.top, next.right, next.bottom);
    if (empty(&dirty)) dirty = (ARect) {0, 0, surface->width, surface->height};
    // The window copies the rest from the buffer before, and may widen the rectangle.
    if (ANativeWindow_lock(surface->window, &surface->buffer, &dirty) != 0) return 0;
    ANativeWindow_Buffer *buffer = &surface->buffer;
    if (dirty.left < 0) dirty.left = 0;
    if (dirty.top < 0) dirty.top = 0;
    if (dirty.right > buffer->width) dirty.right = buffer->width;
    if (dirty.bottom > buffer->height) dirty.bottom = buffer->height;
    uint32_t *bits = buffer->bits;
    for (int y = dirty.top; y < dirty.bottom; y++) {
        memset(bits + y * buffer->stride + dirty.left, 0, (dirty.right - dirty.left) * 4);
    }
    for (int i = 0; picture && i < picture->count; i++) {
        const Placed *placed = &picture->placed[i];
        if (placed->x >= 0 && placed->y >= 0 &&
            placed->x + placed->mask->w <= buffer->width && placed->y + placed->mask->h <= buffer->height) {
            blend(placed, bits, buffer->stride, 0, 0);
        }
    }
    ANativeWindow_unlockAndPost(surface->window);
    return 1;
}

static long long now_nanos(void) {
    struct timespec now;
    clock_gettime(CLOCK_MONOTONIC, &now);
    return now.tv_sec * 1000000000LL + now.tv_nsec;
}

// The earliest start of the events libass got for `track` since the last call (from the demuxer, which
// feeds them under the same lock), or LLONG_MAX when there are none: what's queued from then on is
// stale. Under the AssHandler's lock, on the rendering thread.
JNIEXPORT jlong JNICALL METHOD(newEventsFrom)(JNIEnv *env, jclass clazz, jlong handle, jlong track) {
    Surface *surface = (Surface *) handle;
    const ASS_Track *events = (const ASS_Track *) track;
    if (!events) {
        surface->events_track = NULL;
        return LLONG_MAX;
    }
    if (events != surface->events_track || events->n_events < surface->events_seen) {
        // A new track: what it shows was rendered for no one yet.
        surface->events_track = events;
        surface->events_seen = events->n_events;
        return LLONG_MAX;
    }
    long long from = LLONG_MAX;
    for (int i = surface->events_seen; i < events->n_events; i++) {
        if (events->events[i].Start < from) from = events->events[i].Start;
    }
    surface->events_seen = events->n_events;
    return from;
}

// Renders `track` at `timeMs` with `renderer`, both the AssHandler's and held under its lock, onto the end
// of the queue, which is to have room: a picture of masks copied out of libass, so showing it needs no
// lock. libass's frame is pinned to `frameWidth` by `frameHeight`, the window's buffers, as the atlas
// overlay pins it (the AssHandler's own frame size can still be the video surface's, which would place
// the subtitles outside the video), and its storage to the video's size, 0 when unknown. 1 when the
// moment differs from the one before it, 0 when it doesn't, -1 when it couldn't be rendered.
JNIEXPORT jint JNICALL METHOD(queue)(
        JNIEnv *env, jclass clazz, jlong handle, jlong renderer, jlong track, jlong timeMs,
        jint frameWidth, jint frameHeight, jint videoWidth, jint videoHeight) {
    Surface *surface = (Surface *) handle;
    int changed = 1;
    ASS_Image *images = NULL;
    if (renderer && frameWidth > 0 && frameHeight > 0) {
        // Neither call does anything when the size is unchanged.
        set_frame_size((ASS_Renderer *) renderer, frameWidth, frameHeight);
        if (videoWidth > 0 && videoHeight > 0) set_storage_size((ASS_Renderer *) renderer, videoWidth, videoHeight);
    }
    if (renderer && track) {
        images = render_frame((ASS_Renderer *) renderer, (ASS_Track *) track, timeMs, &changed);
    } else {
        // No track: nothing shows.
        changed = surface->last && surface->last->count;
    }
    Picture *picture = NULL;
    if (changed || !surface->last) {
        picture = masks_picture(surface->masks, images);
        if (!picture) return -1;
    }
    pthread_mutex_lock(&surface->lock);
    if (picture) {
        release_picture(surface, surface->last);
        surface->last = picture;
    }
    surface->last->refs++;
    drop_from(surface, timeMs);
    if (surface->count == QUEUE_SIZE) {
        // Full, which the caller's room() keeps from happening: the oldest goes.
        release_picture(surface, surface->queue[surface->first].picture);
        surface->first = (surface->first + 1) % QUEUE_SIZE;
        surface->count--;
    }
    surface->queue[(surface->first + surface->count++) % QUEUE_SIZE] = (Moment) {timeMs, surface->last};
    pthread_cond_broadcast(&surface->queued);
    pthread_mutex_unlock(&surface->lock);
    return picture != NULL;
}

// Whether the queue holds fewer moments, and pictures fewer bytes, than these.
JNIEXPORT jboolean JNICALL METHOD(room)(JNIEnv *env, jclass clazz, jlong handle, jint moments, jlong bytes) {
    Surface *surface = (Surface *) handle;
    pthread_mutex_lock(&surface->lock);
    int room = surface->count < moments && surface->count < QUEUE_SIZE;
    pthread_mutex_unlock(&surface->lock);
    return room && masks_bytes(surface->masks) < (size_t) bytes;
}

// Drops the queued moments from `timeMs` on, whose subtitles changed.
JNIEXPORT void JNICALL METHOD(dropFrom)(JNIEnv *env, jclass clazz, jlong handle, jlong timeMs) {
    Surface *surface = (Surface *) handle;
    pthread_mutex_lock(&surface->lock);
    drop_from(surface, timeMs);
    pthread_mutex_unlock(&surface->lock);
}

// Under the lock: pops the oldest queued moment, handing its reference to the caller.
static Picture *pop_first(Surface *surface) {
    Picture *picture = surface->queue[surface->first].picture;
    surface->first = (surface->first + 1) % QUEUE_SIZE;
    surface->count--;
    return picture;
}

// Under the lock: shows `picture`, whose reference it takes. 1 when it differs from what showed.
static int show_picture(Surface *surface, Picture *picture) {
    int changed = picture != surface->shown;
    release_picture(surface, surface->shown);
    surface->shown = picture;
    return changed;
}

// The showing thread's: takes the queued moment for `timeMs` to show, dropping those before it. With
// `waitMs`, waits that long for it to be queued. When it still isn't and `fallbackMs` is above 0, the
// newest moment queued before it, no older than that, shows instead: a moment late beats one frozen
// while libass catches up. 2 when that fallback was taken and differs from what showed, 3 when it
// doesn't, 1 when the moment taken differs from what
// shows, 0 when it doesn't, -1 when nothing was taken. Moments before `timeMs` are kept for a fallback
// until something is taken, as long as they're recent.
JNIEXPORT jint JNICALL METHOD(take)(
        JNIEnv *env, jclass clazz, jlong handle, jlong timeMs, jint waitMs, jint fallbackMs) {
    Surface *surface = (Surface *) handle;
    struct timespec until;
    clock_gettime(CLOCK_REALTIME, &until);
    until.tv_nsec += (long) waitMs * 1000000;
    until.tv_sec += until.tv_nsec / 1000000000;
    until.tv_nsec %= 1000000000;
    pthread_mutex_lock(&surface->lock);
    int taken = -1;
    int last = 0;
    for (;;) {
        // Too old for a fallback: they go now.
        while (surface->count && surface->queue[surface->first].time_ms < timeMs - FALLBACK_KEEP_MS) {
            release_picture(surface, pop_first(surface));
        }
        int exact = -1;
        int before = -1;
        for (int i = 0; i < surface->count; i++) {
            long long at = surface->queue[(surface->first + i) % QUEUE_SIZE].time_ms;
            if (at < timeMs) before = i;
            else {
                if (at == timeMs) exact = i;
                break;
            }
        }
        if (exact >= 0) {
            for (int i = 0; i < exact; i++) release_picture(surface, pop_first(surface));
            taken = show_picture(surface, pop_first(surface));
            break;
        }
        // Waited out: once more with what's queued now, then the fallback.
        if (!last) {
            last = !waitMs || pthread_cond_timedwait(&surface->queued, &surface->lock, &until) == ETIMEDOUT;
            continue;
        }
        if (fallbackMs > 0 && before >= 0 &&
                surface->queue[(surface->first + before) % QUEUE_SIZE].time_ms >= timeMs - fallbackMs) {
            for (int i = 0; i < before; i++) release_picture(surface, pop_first(surface));
            taken = show_picture(surface, pop_first(surface)) ? 2 : 3;
        }
        break;
    }
    pthread_mutex_unlock(&surface->lock);
    return taken;
}

// Lets libass pick its fonts again, under the AssHandler's lock: it keeps the face it chose for each font
// name, so fonts added after a line rendered would otherwise never replace the fallback it got. The same
// fonts as nuvio-libass sets up (AssKt.c's nativeAssRenderInit), whose fontconfig file is in place by
// now; setting them empties libass's font, shaping and bitmap caches. False when it can't.
JNIEXPORT jboolean JNICALL METHOD(reloadFonts)(JNIEnv *env, jclass clazz, jlong renderer) {
    if (!renderer || !load_libass() || !set_fonts) return JNI_FALSE;
    const char *tmp = getenv("TMPDIR");
    if (!tmp || !tmp[0]) tmp = "/data/local/tmp";
    char config[PATH_MAX];
    snprintf(config, sizeof(config), "%s/fonts.conf", tmp);
    set_fonts((ASS_Renderer *) renderer, NULL, "sans-serif", ASS_FONTPROVIDER_FONTCONFIG, config, 1);
    return JNI_TRUE;
}

// The showing thread's: draws the moment taken last and posts it for the compositor to show at `atNanos`
// (System.nanoTime's clock), or at once when 0. True when a picture was posted.
JNIEXPORT jboolean JNICALL METHOD(post)(JNIEnv *env, jclass clazz, jlong handle, jlong atNanos) {
    Surface *surface = (Surface *) handle;
    Picture *picture = surface->shown;
    if (!surface->window) return JNI_FALSE;
    ARect next = {0, 0, 0, 0};
    for (int i = 0; picture && i < picture->count; i++) {
        const Placed *placed = &picture->placed[i];
        include(&next, placed->x, placed->y, placed->x + placed->mask->w, placed->y + placed->mask->h);
    }
    // Nothing shows, nor showed.
    if (empty(&next) && empty(&surface->drawn) && !surface->must_draw) return JNI_FALSE;

    if (surface->context == EGL_NO_CONTEXT) {
        if (!draw_window(surface, picture, next)) return JNI_FALSE;
    } else {
        gl_masks_draw(surface->masks_gl, picture, surface->width, surface->height);
        if (surface->presentation_time) {
            // The window keeps the last time it was given: a picture for no frame, or one far off, shows now.
            long long now = now_nanos();
            if (atNanos <= 0 || atNanos > now + 1000000000LL) atNanos = now;
            surface->presentation_time(surface->display, surface->surface, atNanos);
        }
        if (!eglSwapBuffers(surface->display, surface->surface)) {
            __android_log_print(ANDROID_LOG_WARN, TAG, "eglSwapBuffers failed: 0x%x", eglGetError());
            return JNI_FALSE;
        }
    }
    surface->drawn = next;
    surface->must_draw = 0;
    return JNI_TRUE;
}

// Whether a posted picture carries the time its video frame shows at.
JNIEXPORT jboolean JNICALL METHOD(stamped)(JNIEnv *env, jclass clazz, jlong handle) {
    return ((Surface *) handle)->presentation_time != NULL;
}

// Once neither thread uses it any more.
JNIEXPORT void JNICALL METHOD(release)(JNIEnv *env, jclass clazz, jlong handle) {
    Surface *surface = (Surface *) handle;
    stop_gl(surface);
    if (surface->window) ANativeWindow_release(surface->window);
    drop_from(surface, LLONG_MIN);
    release_picture(surface, surface->last);
    release_picture(surface, surface->shown);
    pthread_cond_destroy(&surface->queued);
    pthread_mutex_destroy(&surface->lock);
    masks_free(surface->masks);
    free(surface);
}
