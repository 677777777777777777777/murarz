#version 150
uniform sampler2D Sampler0;
uniform vec4 Rect;    // x, y, szer, wys w pikselach
uniform vec4 Params;  // promień, hover, rozmycie
out vec4 fragColor;

float sdf(vec2 p, vec2 b, float r) {
    vec2 q = abs(p) - b + r;
    return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
}

vec3 blur(vec2 px, vec2 res) {
    vec3 sum = vec3(0.0);
    for (int i = 0; i < 32; i++) {
        float a = float(i) * 2.39996;
        float r = sqrt((float(i) + 0.5) / 32.0) * Params.z;
        sum += texture(Sampler0, (px + vec2(cos(a), sin(a)) * r) / res).rgb;
    }
    return sum / 32.0;
}

void main() {
    vec2 res = vec2(textureSize(Sampler0, 0));
    vec2 hs = Rect.zw * 0.5;
    vec2 p = gl_FragCoord.xy - (Rect.xy + hs);
    float r = min(Params.x, min(hs.x, hs.y));
    float d = sdf(p, hs, r);
    if (d > 0.5) { fragColor = vec4(0.0, 0.0, 0.0, 0.3 * exp(-d / 9.0)); return; }

    vec2 n = normalize(vec2(
        sdf(p + vec2(1, 0), hs, r) - sdf(p - vec2(1, 0), hs, r),
        sdf(p + vec2(0, 1), hs, r) - sdf(p - vec2(0, 1), hs, r)) + 0.00001);
    float bevel = min(min(hs.x, hs.y), 36.0);
    float edge = 1.0 - clamp(-d / bevel, 0.0, 1.0);
    vec2 bend = -n * edge * edge * edge * bevel * 1.4;  // załamanie przy krawędzi
    vec2 px = gl_FragCoord.xy;

    vec3 col = vec3(blur(px + bend * 1.12, res).r, blur(px + bend, res).g, blur(px + bend * 0.88, res).b);
    float l = dot(col, vec3(0.299, 0.587, 0.114));
    col = mix(vec3(l), col, 1.35) * 0.86;
    col = mix(col, vec3(0.85, 0.92, 1.0), 0.08 + Params.y * 0.14);

    float light = pow(abs(dot(n, normalize(vec2(-0.6, 0.8)))), 3.0);
    col += smoothstep(3.0, 0.0, -d) * (0.18 + 0.65 * light);
    col += edge * edge * 0.07;
    col += max(p.y / hs.y, 0.0) * 0.05;
    fragColor = vec4(col, clamp(0.5 - d, 0.0, 1.0));
}
