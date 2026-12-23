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
