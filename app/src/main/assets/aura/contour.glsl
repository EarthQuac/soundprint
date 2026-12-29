out vec3 emission;
out float across;

struct Strand { vec2 p; vec2 normal; float hue; float light; float width; };

Strand shape(int world,float x,float j) {
    float a=TAU*x;
    vec2 n=polar(a);
    float f=2.*j-1.;
    float key=step(.5,mod(float(gl_InstanceID)+1.,5.));
    float time=T*.86;
    if (world==SILK) {
        float waist=.48+.12*sin(time*.54)+.11*PAN;
        float q=x+.17*sin(3.14159265*x)*(.5-waist)*3.;
        float b=cos(9.*q+time*.60);
        float cur=.58*sin(6.6*q-time)+.29*sin(11.*q+time*.56);
        float y=cur+f*(.63*sin(5.*q-time*.51)+.39*b)+.49*f*f*b+.13*f*f*f;
        float wave=.31+.22*LEVEL+.28*BASS+.32*HIT;
        vec2 p=vec2((2.*x-1.)*aspect().x*1.09, y*wave+.09*sin(.61*T));
        p.y+=.055*MID*sin(14.*q+time+f);
        float accent=mod(float(gl_InstanceID),max(1.,floor(COUNT/17.)))<.5 ? 1. : 0.;
        float power=mix(.059*68./COUNT,.29,accent)*(1.-.32*f);
        return Strand(p,vec2(0.,1.),.5+.48*cos(5.*q+.71*time),power,1.15+accent*.72);
    }
    if (world==INFINITY_WORLD) {
        // Travel through a continuous tube, with a changing helical cross-section.
        // Only the playback clock and the artwork palette drive this world.
        float z=tunnelDepth(j);
        float s=FLIGHT*.119+z;
        float theta=a-tunnelTwist(z);
        float ribs=sin(3.*theta+.51*sin(s*2.31))+.44*cos(7.*theta+s*3.71);
        float r=.155/(.048+1.64*z*z);
        r*=1.+(.128+.027*sin(s*1.77))*ribs+.039*sin(15.*theta-5.13*s);
        float flare=1.+2.5*sq(sin(2.*theta+3.12*s));
        float h=.5+.5*sin(2.*theta+1.72*s);
        float lum=smoothstep(0.,.09,z)*smoothstep(0.,.12,1.-z)*flare;
        lum*=mix(.154,.039,key)*80./COUNT;
        return Strand(tunnelCentre(z)+r*n,n,.39+.34*cos(12.*z+FLIGHT*.59)+.28*h*h,lum,1.15+.8*(1.-key));
    }
    if (world==PULSE) {
        float b=j*3.14159265;
        float c=cos(b), s=sin(b);
        vec3 v=vec3(n.x*s,c,n.y*s);
        v.xz=rot(T*.37)*v.xz;
        v.yz=rot(.83+.45*sin(T*.43))*v.yz;
        float ripple=sin(v.x*9.+T*2.)*cos(v.y*7.-T)*sin(v.z*5.+TIME);
        float r=pulseSize()*(1.+(.055+.13*MID)*ripple+.029*HIGH*sin(a*14.+T*4.));
        vec2 p=rot(.34*T)*v.xy;
        return Strand(p*r,normalize(p+vec2(.0001)),.5+.46*v.y,
            (.019+.035*sq(v.z+1.))*64./COUNT,1.3);
    }
    if (world==ECLIPSE) {
        float flare=sq(.5+.5*cos(5.*a+T+2.*sin(3.*a-T*.6)));
        float plume=flare*(.07+.12*MID+.14*HIT)+(.016+.06*HIGH)*sin(a*31.+T*3.);
        float arc=(.025+plume)*sin(j*3.14159265)*sin(11.*a+j*5.+T);
        float r=radius()+.012+j*j*(.045+plume)+arc;
        float glow=(.01+.048*flare)*56./COUNT;
        return Strand(n*r,n,.5+.5*cos(a+T*.33),glow,1.18);
    }
    // Contours disperse into the nebula, leaving only the particle field.
    return Strand(n*(.63+j*1.7)+.17*polar(a*7.+T),n,j,0.,1.);
}

void main() {
    float x=float(gl_VertexID/2)/SEGMENTS;
    across=float(gl_VertexID%2)*2.-1.;
    float j=(float(gl_InstanceID)+.5)/COUNT;
    int src=SOURCE;
    int dst=DEST;
    Strand s=shape(src,x,j);
    if (src!=dst) {
        Strand d=shape(dst,x,j);
        float m=PROGRESS;
        s.p=mix(s.p,d.p,m);
        s.p*=1.-.28*sin(m*3.14159265);
        s.normal=mix(s.normal,d.normal,m);
        s.width=mix(s.width,d.width,m);
        s.light=mix(s.light,d.light,m);
        s.hue=mix(s.hue,d.hue,m);
    }
    float energy=mix(.8+.44*LEVEL+.6*HIT,1.16,weight(INFINITY_WORLD));
    emission=palette(s.hue)*s.light*energy;
    gl_Position=project(s.p+s.normal*across*s.width*max(2.,edge()*.0046)/edge());
}
