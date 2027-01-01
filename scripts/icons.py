# Writes the app icons (vector drawables) into app/src/main/res. Run it from the root of the repo.
# The same drawing for web pages and stores is in assets/brand.
import math,os
R='app/src/main/res/'
def blade(pts,r=2.5):
    n=len(pts);o=[]
    for i in range(n):
        a,p,b=pts[i-1],pts[i],pts[(i+1)%n]
        def nrm(u,v):
            dx,dy=v[0]-u[0],v[1]-u[1];l=math.hypot(dx,dy);return dy/l*r,-dx/l*r
        q=nrm(a,p);w=nrm(p,b)
        o.append((p[0]+q[0],p[1]+q[1],p[0]+w[0],p[1]+w[1]))
    f=lambda x:('%.2f'%x).rstrip('0').rstrip('.')
    return ''.join(f"{'M' if i==0 else 'L'}{f(x1)},{f(y1)} A{r},{r} 0 0 1 {f(x2)},{f(y2)} " for i,(x1,y1,x2,y2) in enumerate(o))+'Z'
L=[(20,27),(42,27),(65,83),(43,83)];Rr=[(66,27),(88,27),(65,83),(43,83)]
# clockwise on screen, so the normals point outwards
LP,RP=blade(L),blade(Rr)
grad=lambda x1,y1,x2,y2,a,b:f'''<aapt:attr name="android:fillColor">
          <gradient android:type="linear" android:startX="{x1}" android:startY="{y1}" android:endX="{x2}" android:endY="{y2}" android:startColor="{a}" android:endColor="{b}" />
        </aapt:attr>'''
CUR='M70,65 H89 A4,4 0 0 1 93,69 V72.5 A4,4 0 0 1 89,76.5 H70 A4,4 0 0 1 66,72.5 V69 A4,4 0 0 1 70,65 Z'
head='<?xml version="1.0" encoding="utf-8"?>\n'
ns='xmlns:android="http://schemas.android.com/apk/res/android"\n  xmlns:aapt="http://schemas.android.com/aapt"'
def front(light,cursor):
    c=('#FF2FDCFA','#FF0098DC') if light else ('#FF7DF0FF','#FF00B4F0')
    return head+f'''<!-- A V of two panes of glass and a cursor. Made for the middle 72 of 108, what a launcher shows of it. -->
<vector {ns}
  android:width="108dp"
  android:height="108dp"
  android:viewportWidth="108"
  android:viewportHeight="108">
  <group android:translateX="18" android:translateY="18" android:scaleX="0.6667" android:scaleY="0.6667">
    <group android:translateX="3" android:translateY="9.5" android:scaleX="0.78" android:scaleY="0.78">
      <path android:pathData="{RP}">
        {grad(43,27,56.5,83,'#FF5B9DFF','#FF1B4FD8')}
      </path>
      <path android:fillAlpha="0.86" android:pathData="{LP}">
        {grad(20,27,42.5,83,*c)}
      </path>
      <!-- Where one lies over the other it is lighter. -->
      <group>
        <clip-path android:pathData="M20,27 H42 L65,83 H43 Z" />
        <path android:fillColor="#80FFFFFF" android:pathData="M88,27 H66 L43,83 H65 Z" />
      </group>
      <path android:pathData="M20,25.5 H42 M66,25.5 H88" android:strokeColor="#BFFFFFFF" android:strokeLineCap="round" android:strokeWidth="2.5" />
    </group>
    <path android:fillColor="{cursor}" android:pathData="{CUR}" />
  </group>
</vector>
'''
def mono(w,vp,tx,ty,s):
    return head+f'''<vector xmlns:android="http://schemas.android.com/apk/res/android"
  android:width="{w}dp"
  android:height="{w}dp"
  android:viewportWidth="{vp}"
  android:viewportHeight="{vp}">
  <group android:translateX="{tx}" android:translateY="{ty}" android:scaleX="{s}" android:scaleY="{s}">
    <group android:translateX="3" android:translateY="9.5" android:scaleX="0.78" android:scaleY="0.78">
      <path android:fillColor="#FFFFFFFF" android:pathData="{LP}" />
      <path android:fillAlpha="0.55" android:fillColor="#FFFFFFFF" android:pathData="{blade([(66,27),(88,27),(68,76),(57,49)])}" />
    </group>
    <path android:fillColor="#FFFFFFFF" android:pathData="{CUR}" />
  </group>
</vector>
'''
def ground(a,b): return head+f'''<vector {ns}
  android:width="108dp"
  android:height="108dp"
  android:viewportWidth="108"
  android:viewportHeight="108">
  <path android:pathData="M0,0 H108 V108 H0 Z">
    {grad(18,18,54,90,a,b)}
  </path>
</vector>
'''
def adaptive(bg,fg): return head+f'''<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
  <background android:drawable="{bg}" />
  <foreground android:drawable="{fg}" />
  <monochrome android:drawable="@drawable/icon_mono" />
</adaptive-icon>
'''
os.makedirs(R+'mipmap-anydpi',exist_ok=True)
for p,t in {'drawable/icon_front.xml':front(True,'#FF1E293B'),'drawable/icon_front_dark.xml':front(False,'#FFF3F8FC'),'drawable/icon_mono.xml':mono(108,108,18,18,.6667),
 'drawable/ic_stat.xml':mono(24,78,-16.5,-13.5,1),'drawable/icon_ground.xml':ground('#FFE9F9FF','#FFB5E3F6'),'drawable/icon_ground_dark.xml':ground('#FF22324D','#FF0A1120'),
 'mipmap-anydpi/ic_launcher.xml':adaptive('@drawable/icon_ground','@drawable/icon_front'),'mipmap-anydpi/ic_launcher_white.xml':adaptive('@android:color/white','@drawable/icon_front'),'mipmap-anydpi/ic_launcher_dark.xml':adaptive('@drawable/icon_ground_dark','@drawable/icon_front_dark')}.items(): open(R+p,'w').write(t)
