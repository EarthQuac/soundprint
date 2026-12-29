#version 300 es
precision highp float;
precision highp int;
uniform vec4 u[7];
#define SOURCE int(u[0].x)
#define DEST int(u[0].y)
#define PROGRESS u[0].z
#define T u[0].w
#define LEVEL u[1].x
#define BASS u[1].y
#define MID u[1].z
#define HIGH u[1].w
#define HIT u[2].x
#define TRAVEL u[2].y
#define PAN u[2].z
#define BUILD u[2].w
#define AGE u[3].w
#define WAVE u[4].w
#define RES u[5].xy
#define COUNT u[5].z
#define TIME u[5].w
#define SEGMENTS u[6].x
#define FLIGHT u[6].y
#define TAU 6.283185307
#define SILK 0
#define INFINITY_WORLD 1
#define PULSE 2
#define ECLIPSE 3
#define DREAM 4

float weight(int id) {
    return mix(SOURCE == id ? 1. : 0., DEST == id ? 1. : 0., PROGRESS);
}
float sat(float x) { return clamp(x,0.,1.); }
float sq(float x) { return x*x; }
vec2 polar(float a) { return vec2(cos(a),sin(a)); }
mat2 rot(float a) { vec2 v=polar(a); return mat2(v.x,v.y,-v.y,v.x); }
float edge() { return min(RES.x,RES.y); }
vec2 aspect() { return RES / edge(); }
vec3 palette(float hue) {
    vec3 a=mix(u[3].rgb,vec3(.286,.867,1.),.32);
    vec3 b=mix(u[4].rgb,vec3(.733,.439,1.),.32);
    return mix(a,b,sat(hue));
}
float radius() { return .565+.052*BASS+.052*HIT+.015*sin(T); }
float pulseSize() { return .48+.10*BASS+.115*HIT-.045*BUILD; }
float hash(float x) {
    x=fract(x*.1031);
    x*=x+33.33;
    return fract(x*(x+x));
}
// World-space bends are sampled ahead of the moving camera. Rings and dust
// follow the same centreline. The separate slow waves avoid a short repeat.
float tunnelDepth(float seed) { return fract(seed - FLIGHT*.119); }
vec2 tunnelCentre(float z) {
    float s=FLIGHT*.119+z;
    return z*vec2(.235*sin(3.17*s)+.095*cos(5.81*s+.6),
                  .205*cos(2.43*s)+.113*sin(4.37*s+.9));
}
float tunnelTwist(float z) {
    float s=FLIGHT*.119+z;
    return 2.78*s+.64*sin(1.53*s)+.29*cos(3.23*s)+.41*sin(FLIGHT*.147);
}

// Project onto the short edge so a circle stays round on rotation.
vec4 project(vec2 p) {
    return vec4(p / aspect(),0.,1.);
}
