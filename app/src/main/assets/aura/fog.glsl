in vec2 uv;
uniform sampler2D grain;
out vec4 frag;
float cloud(vec2 p) {
    float sum=0.;
    float amp=.52;
    for(int i=0;i<5;i++){
        sum+=texture(grain,p).r*amp;
        p=mat2(1.72,1.17,-1.17,1.72)*p+.43;
        amp*=.51;
    }
    return sum;
}
void main() {
    vec2 p=(uv*2.-1.)*aspect();
    float r=length(p);
    float tunnel=weight(INFINITY_WORLD);
    float phase=T*.28;
    vec2 h=.37*mix(polar(phase),polar(FLIGHT*.23),tunnel);
    float power=mix(.42+.29*LEVEL+.38*HIT,.68,tunnel);
    vec3 fog=palette(.12)*exp(-2.4*dot(p-h,p-h))+palette(.9)*exp(-3.*dot(p+h,p+h));
    fog*=power*(.085+.072*tunnel);
    float dream=weight(DREAM);
    if (dream>0.) {
        vec2 q=rot(.32+.17*sin(phase*.31))*p;
        q+=.13*polar(phase)+vec2(.1*PAN,.057*BASS*sin(r*5.-phase));
        vec2 v=q*.019+vec2(.47+.00073*phase,.22);
        float warp=cloud(v*.73+vec2(0.,.00039*phase));
        float mist=cloud(v+vec2(.011*warp,.008*warp));
        float d=q.y+.21*sin(q.x*2.+phase*.44)+(warp-.5)*1.38;
        float density=exp(-d*d*2.9)*sq(sat((mist-.26)*2.1));
        vec3 hue=palette(.52+.49*sin(2.*q.x+warp*6.+phase*.27));
        fog+=dream*(hue*density*(.42+.29*MID)+vec3(.14)*sq(density)
             +palette(.78)*sq(mist)*.092);
    }
    frag=vec4(fog,1.);
}
