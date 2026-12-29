in vec2 uv;
uniform sampler2D field;
uniform sampler2D halo;
uniform sampler2D bloom;
uniform sampler2D atmosphere;
out vec4 frag;
void main() {
    vec2 p=(uv*2.-1.)*aspect()/mix(.42,1.,INTRO);
    float r=length(p);
    vec3 core=texture(field,uv).rgb;
    vec3 nearGlow=texture(halo,uv).rgb;
    vec3 farGlow=texture(bloom,uv).rgb;
    vec3 c=core*1.3+nearGlow*.96+farGlow*1.54+texture(atmosphere,uv).rgb;
    c+=sq(max(max(nearGlow.r,nearGlow.g),nearGlow.b))*vec3(.5);
    float sphere=weight(PULSE);
    if(sphere>0.) {
        float diff=r-pulseSize();
        float front=abs(diff-.02-AGE*1.18);
        float shock=WAVE*sat(1.-AGE*1.38);
        c+=sphere*(palette(.37)*(.24*exp(-abs(diff)*20.)+.14*exp(-r*r*12.))
            +palette(.67)*shock*(.8*exp(-front*112.)+.28*exp(-front*14.)));
    }
    float eclipse=weight(ECLIPSE);
    if(eclipse>0.) {
        float d=r-radius();
        vec2 n=p/max(.001,r);
        float angle=dot(n,polar(T*.41));
        float energy=.67+.52*sq(angle)+.48*HIT;
        vec3 corona=palette(.5+.5*angle)*energy*(.9*exp(-abs(d)*124.)+.32*exp(-abs(d)*9.));
        corona+=vec3(.64)*exp(-abs(d)*242.);
        c=mix(c,(c+corona)*smoothstep(-.012,.001,d),eclipse);
    }
    // Preserve saturated shadows and roll brilliant highlights gently into white.
    c*=1.-.37*smoothstep(.35,1.36,length(uv*2.-1.));
    c=vec3(1.)-exp(-c*1.32);
    float dither=fract(52.982*fract(dot(gl_FragCoord.xy,vec2(.06711,.00584))))-.5;
    frag=vec4(c+vec3(.003,.004,.012)+dither/255.,1.);
}
