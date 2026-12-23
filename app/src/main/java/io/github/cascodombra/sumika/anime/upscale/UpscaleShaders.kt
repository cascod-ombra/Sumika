package io.github.cascodombra.sumika.anime.upscale

/** One step of the network: its program text and which earlier pictures it reads (0 = the video frame, 1 = first step…). */
internal class NetworkPass(val inputs: List<Int>, val body: String)

/** Reads an asset made of "//!PASS inputs" blocks. What comes before the first one is the licence. */
internal fun parseNetwork(text: String): List<NetworkPass> = text.split("//!PASS ").drop(1).map { block ->
    val line = block.substringBefore('\n')
    NetworkPass(line.trim().split(' ').map { it.toInt() }, block.substringAfter('\n'))
}

internal object UpscaleShaders {
    /**
     * One triangle over the whole target. Pictures inside the stage keep their first row at the top, as the network
     * expects, while GL counts from the bottom: [flip] turns the frame on the way in and back on the way out.
     */
    fun vertex(flip: Boolean) = """#version 300 es
        out highp vec2 uv;
        void main() {
            vec2 p = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));
            uv = ${if (flip) "vec2(p.x, 1.0 - p.y)" else "p"};
            gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);
        }
    """.trimIndent()

    /** The decoder's frame, as it is. */
    val FRAME = """#version 300 es
        #extension GL_OES_EGL_image_external_essl3 : require
        precision highp float;
        in highp vec2 uv;
        uniform samplerExternalOES t0;
        uniform mat4 frame;
        out vec4 o;
        void main() { o = vec4(texture(t0, (frame * vec4(uv, 0.0, 1.0)).xy).rgb, 1.0); }
    """.trimIndent()

    /** The side of the squares the frame is checked and redrawn in. Wider than the network can see, see [SPREAD]. */
    const val TILE = 16

    /** How far outside a square a change still counts for it: beyond this it no longer shows in the detail. */
    const val BORDER = 4

    /**
     * The squares marked in t7, and only those: [mark] is "r" for the ones that changed, "g" for these and the ones
     * around them. The others become nothing before any pixel is drawn.
     */
    fun tiles(mark: String) = """#version 300 es
        out highp vec2 uv;
        uniform highp sampler2D t7;
        uniform highp vec2 size;
        void main() {
            int across = textureSize(t7, 0).x, n = gl_VertexID / 6, k = gl_VertexID % 6;
            ivec2 cell = ivec2(n % across, n / across);
            vec2 corner = vec2(k == 1 || k > 3 ? 1.0 : 0.0, k == 2 || k == 3 || k == 5 ? 1.0 : 0.0);
            uv = (vec2(cell) + corner) * $TILE.0 / size;
            gl_Position = texelFetch(t7, cell, 0).$mark > 0.5 ? vec4(uv * 2.0 - 1.0, 0.0, 1.0) : vec4(2.0, 2.0, 2.0, 1.0);
        }
    """.trimIndent()

    /**
     * One pixel per square: did the frame (t0) move away from what its detail was made from (t1)? The comparison is
     * never with the frame before, so a slow fade adds up and is seen (only the strip around a square may be newer, when
     * its neighbour was redrawn meanwhile). The limit is above what compression leaves on
     * still pictures and below what the eye sees in the detail.
     */
    val CHANGED = """#version 300 es
        precision highp float;
        uniform highp sampler2D t0;
        uniform highp sampler2D t1;
        uniform float everything;
        out vec4 o;
        const float LIMIT = 4.5 / 255.0;
        void main() {
            ivec2 from = ivec2(gl_FragCoord.xy) * $TILE - $BORDER;
            ivec2 last = min(from + ${TILE + 2 * BORDER - 1}, textureSize(t0, 0) - 1);
            from = max(from, ivec2(0));
            float most = everything;
            for (int y = from.y; y <= last.y && most <= LIMIT; y++) {
                for (int x = from.x; x <= last.x; x++) {
                    vec3 d = abs(texelFetch(t0, ivec2(x, y), 0).rgb - texelFetch(t1, ivec2(x, y), 0).rgb);
                    most = max(most, max(d.r, max(d.g, d.b)));
                }
            }
            o = vec4(most > LIMIT ? 1.0 : 0.0, 0.0, 0.0, 1.0);
        }
    """.trimIndent()

    /**
     * Adds the squares around the changed ones. Each step of the network reads one pixel further: the outer squares
     * give the changed ones everything they read, and are themselves not kept.
     */
    val SPREAD = """#version 300 es
        precision highp float;
        uniform highp sampler2D t0;
        out vec4 o;
        void main() {
            ivec2 at = ivec2(gl_FragCoord.xy), last = textureSize(t0, 0) - 1;
            float near = 0.0;
            for (int y = -1; y <= 1; y++) for (int x = -1; x <= 1; x++)
                near = max(near, texelFetch(t0, clamp(at + ivec2(x, y), ivec2(0), last), 0).r);
            o = vec4(texelFetch(t0, at, 0).r, near, 0.0, 1.0);
        }
    """.trimIndent()

    /** The same pixels, somewhere else. */
    val KEEP = """#version 300 es
        precision mediump float;
        uniform mediump sampler2D t0;
        out vec4 o;
        void main() { o = texelFetch(t0, ivec2(gl_FragCoord.xy), 0); }
    """.trimIndent()

    fun network(pass: NetworkPass) = buildString {
        append("#version 300 es\nprecision mediump float;\nin highp vec2 uv;\nout vec4 o;\n")
        pass.inputs.indices.forEach { append("uniform mediump sampler2D t$it;\n") }
        append(pass.body)
    }

    /**
     * Straight to the screen's size: the frame enlarged, plus the detail the network found (four values per pixel,
     * a grid twice as fine). Anime4K first builds the picture at twice the size and scales that again. The result
     * stays close to the range of the pixels around it, so outlines get no bright halo.
     */
    val FINAL = """#version 300 es
        precision highp float;
        in highp vec2 uv;
        uniform mediump sampler2D t0;
        uniform highp sampler2D t1;
        out vec4 o;
        const vec3 LUMA = vec3(0.2126, 0.7152, 0.0722);
        float detail(ivec2 p, ivec2 last) {
            p = clamp(p, ivec2(0), last);
            return texelFetch(t1, p >> 1, 0)[(p.y & 1) * 2 + (p.x & 1)];
        }
        float light(ivec2 p, ivec2 last) { return dot(texelFetch(t0, clamp(p, ivec2(0), last), 0).rgb, LUMA); }
        void main() {
            ivec2 size = textureSize(t0, 0);
            vec3 c = texture(t0, uv).rgb;
            vec2 g = uv * vec2(size) * 2.0 - 0.5;
            ivec2 b = ivec2(floor(g));
            vec2 f = g - floor(g);
            ivec2 fine = size * 2 - 1;
            float d = mix(
                mix(detail(b, fine), detail(b + ivec2(1, 0), fine), f.x),
                mix(detail(b + ivec2(0, 1), fine), detail(b + ivec2(1, 1), fine), f.x), f.y);
            ivec2 n = ivec2(floor(uv * vec2(size) - 0.5));
            ivec2 last = size - 1;
            float l0 = light(n, last), l1 = light(n + ivec2(1, 0), last);
            float l2 = light(n + ivec2(0, 1), last), l3 = light(n + ivec2(1, 1), last);
            float lo = min(min(l0, l1), min(l2, l3)), hi = max(max(l0, l1), max(l2, l3));
            float slack = (hi - lo) * 0.12 + 0.004;
            float y = dot(c, LUMA);
            o = vec4(c + clamp(y + d, lo - slack, hi + slack) - y, 1.0);
        }
    """.trimIndent()
}
