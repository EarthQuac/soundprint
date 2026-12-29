in vec3 emission;
in float across;
out vec4 frag;
void main() { frag=vec4(emission*(1.-abs(across)),1.); }
