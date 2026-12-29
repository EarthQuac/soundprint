in vec3 emission;
out vec4 frag;
void main() {
    vec2 p=gl_PointCoord*2.-1.;
    frag=vec4(emission*sq(max(0.,1.-dot(p,p))),1.);
}
