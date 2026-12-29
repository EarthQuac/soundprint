out vec3 emission;

vec3 mote(int world, vec3 seed) {
    float a=seed.x*TAU;
    float z=fract(seed.z-TRAVEL);
    float fade=smoothstep(0.,.13,z)*smoothstep(0.,.17,1.-z);
    if (world==PULSE) {
        float y=seed.y*2.-1.;
        vec3 v=vec3(polar(a+T*.41)*sqrt(max(0.,1.-y*y)),y);
        v.yz=rot(T*.24)*v.yz;
        float r=pulseSize()*(1.+.075*sin(6.*v.x+T)*cos(8.*v.y-T));
        r+=sq(seed.z)*(.041+WAVE*AGE*exp(-AGE*3.)*3.);
        return vec3(v.xy*r,.32+.65*sq(1.-abs(v.z)));
    }
    if (world==ECLIPSE) {
        float r=radius()+.025+sq(seed.y)*(.52+.18*sin(7.*a+T));
        return vec3(polar(a+T*(.23+.18*seed.y))*r,.35+.36*seed.z);
    }
    if (world==SILK) {
        float x=seed.x;
        float y=.32*sin(6.6*x-.86*T)+.11*sin(11.*x+T*.48);
        float v=seed.y-.5;
        return vec3((2.*x-1.)*aspect().x+.04*sin(T+z*8.),y+v*(.23+z*z*(1.2+HIGH)),.32*fade);
    }
    if (world==INFINITY_WORLD) {
        float depth=tunnelDepth(seed.z);
        float visibility=smoothstep(0.,.13,depth)*smoothstep(0.,.17,1.-depth);
        float r=(.14+1.04*seed.y)/(.12+depth*1.6);
        vec2 pos=tunnelCentre(depth)+polar(a+tunnelTwist(depth))*r;
        return vec3(pos,visibility*(.34+.7*(1.-depth)));
    }
    float depth=fract(seed.z-TRAVEL*.29);
    vec2 p=(seed.xy*2.-1.)*aspect()*1.26/(.38+depth);
    p+=.14*polar(T*.25+seed.z*10.)+.12*PAN;
    return vec3(p,sat(depth*9.)*sat((1.-depth)*8.)*(1.1-depth*.7));
}

void main() {
    float i=float(gl_VertexID);
    vec3 seed=vec3(hash(i+.71),hash(i+43.32),hash(i+87.87));
    vec3 p=mote(SOURCE,seed);
    if (SOURCE!=DEST) p=mix(p,mote(DEST,seed),PROGRESS);
    float shine=.28+.72*sq(sin(i*1.73+TIME*(.8+seed.y*1.5)));
    float tunnel=weight(INFINITY_WORLD);
    float energy=p.z*shine*mix(.34+.89*HIGH+.3*HIT,.72,tunnel);
    emission=mix(palette(seed.z),vec3(1.),seed.y*.38)*energy;
    gl_Position=project(p.xy);
    gl_PointSize=clamp((1.55+sq(seed.z)*2.+mix(HIGH,.42,tunnel))*edge()/570.,1.3,6.);
}
