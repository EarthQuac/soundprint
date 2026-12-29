in vec2 uv;
uniform sampler2D field;
out vec4 frag;
void main() {
    vec2 v=1.0/vec2(textureSize(field,0));
    vec2 w=vec2(v.x,-v.y);
    vec3 c=texture(field,uv).rgb*4.;
    c+=texture(field,uv+v).rgb+texture(field,uv-v).rgb;
    c+=texture(field,uv+w).rgb+texture(field,uv-w).rgb;
    frag=vec4(c*.125,1.);
}
