"""VeyraMail animated diagram. Visual reference: Signet (HIT-Champion/Signet).
Run: python generate_architecture.py
Requires Pillow, NumPy, FFmpeg and either CairoSVG or Playwright + Chrome.
Uses the existing VeyraMail PNG icon from Mail Client resources.
"""
from pathlib import Path
from html import escape
from PIL import Image
import io,base64,math,tempfile,subprocess
try:
 import cairosvg
except (ImportError, OSError):
 cairosvg=None
D=Path(__file__).resolve().parent
W,H=1680,900
C={'app':('#dae8fc','#6c8ebf'),'id':('#e1d5e7','#9673a6'),'proc':('#ffe6cc','#d79b00'),'data':('#fff2cc','#d6b656'),'perf':('#d5e8d4','#82b366'),'trust':('#f8cecc','#b85450'),'gw':('#e3f4f0','#3d8b7d'),'ops':('#f5f5f5','#8c959f'),'user':('#ffffff','#8c959f')}
GRAY='#57606a'; INK='#24292f'; T=6.4
im=Image.open(D.parents[1]/'Mail Client/src/main/resources/icons/veyra-512.png').convert('RGBA'); im.thumbnail((160,160)); buf=io.BytesIO(); im.save(buf,format='PNG'); LOGO='data:image/png;base64,'+base64.b64encode(buf.getvalue()).decode()
def text(x,y,s,size=13,weight=400,color=INK,anchor='middle',extra=''):
 return f'<text x="{x}" y="{y}" font-size="{size}" font-weight="{weight}" fill="{color}" text-anchor="{anchor}" {extra}>{escape(s)}</text>'
def rect(x,y,w,h,f,s='none',sw=1,r=8,extra=''):
 return f'<rect x="{x}" y="{y}" width="{w}" height="{h}" rx="{r}" fill="{f}" stroke="{s}" stroke-width="{sw}" {extra}/>'
def circ(x,y,r,f,s='none',sw=1):
 return f'<circle cx="{x}" cy="{y}" r="{r}" fill="{f}" stroke="{s}" stroke-width="{sw}"/>'
def p(d,f,s='none',sw=1):
 return f'<path d="{d}" fill="{f}" stroke="{s}" stroke-width="{sw}" stroke-linejoin="round" stroke-linecap="round"/>'
def icon(n):
 if n=='veyra': return f'<image x="1" y="1" width="30" height="30" href="{LOGO}" xlink:href="{LOGO}"/>'
 if n=='cloudflare':return p('M2 23 C-1 17 4 13 10 14 C12 5 25 4 27 16 L23 23 Z','#f48120')+p('M23 23 L25 16 C29 13 34 16 32 23 Z','#faae40')
 if n=='spring':return circ(16,16,14,'#6db33f')+p('M5 22 C2 12 13 7 21 10 Q25 10 27 5 Q32 24 17 25 Q9 26 5 22 Z','white')+p('M5 23 Q19 19 25 11','none','#6db33f',1.8)
 if n=='docker':return ''.join(rect(x,y,5,5,'#2496ed',r=.5) for x,y in [(3,12),(9,12),(15,12),(21,12),(9,6),(15,6),(15,0)])+p('M0 18 H25 Q28 13 32 16 L29 20 Q25 21 24 22 C18 31 5 30 0 18 Z','#2496ed')
 if n=='gmail':return p('M2 27 V8 L8 13 V27 Z','#4285f4')+p('M24 27 V13 L30 8 V27 Z','#34a853')+p('M2 8 V5 Q2 2 6 4 L16 12 L26 4 Q30 2 30 5 V8 L16 20 Z','#ea4335')+p('M2 8 L8 13 V7 L5 4 Q2 2 2 8 Z','#c5221f')+p('M24 7 V13 L30 8 Q30 2 27 4 Z','#fbbc04')
 if n=='google':return p('M28 16 H16 V21 H23 A8 8 0 0 1 10 24 L6 28 A14 14 0 0 0 28 16 Z','#4285f4')+p('M10 24 A9 9 0 0 1 7 13 L2 10 A14 14 0 0 0 6 28 Z','#34a853')+p('M7 13 A9 9 0 0 1 12 7 L9 2 A14 14 0 0 0 2 10 Z','#fbbc05')+p('M12 7 A9 9 0 0 1 23 9 L27 5 A14 14 0 0 0 9 2 Z','#ea4335')
 if n=='mysql':return p('M4 8 C8 3 14 5 17 8 Q24 8 29 15 L25 15 Q19 11 16 13 Q19 15 21 18 L18 23 Q16 17 13 16 Q9 17 8 13 Q7 10 4 8 Z','none','#00758f',1.6)+text(16,29,'MySQL',8,700,'#00758f')
 if n=='java':return p('M14 2 Q5 8 16 12 M19 2 Q26 5 16 10 Q10 14 18 16','none','#e76f00',1.8)+p('M7 17 Q7 26 16 26 Q24 26 24 17 M24 17 Q31 17 29 21 Q27 23 24 22 M3 28 Q15 32 29 28','none','#527a99',2)
 if n=='shield':return p('M16 2 L28 7 V16 Q27 24 16 30 Q5 24 4 16 V7 Z','#b85450')+p('M10 16 L14 20 L22 11','none','white',2.6)
 if n=='folder':return p('M2 8 H13 L17 12 H30 V27 H2 Z','#d6a33d')+p('M2 14 H30 L27 27 H2 Z','#f4cf72')
 return ''
def badge(x,y,n,s,r=16):return circ(x,y,r,'white',s)+f'<g transform="translate({x-r+2} {y-r+2}) scale({(2*r-4)/32})">{icon(n)}</g>'
def box(x,y,w,h,k,title,subs=(),team=False,logos=()):
 f,s=C[k]; q=rect(x,y,w,h,f,s,2.2 if team else 1.05); ty=y+h/2-len(subs)*8+1
 q+=text(x+w/2,ty,title,14.5,600)
 for i,v in enumerate(subs):q+=text(x+w/2,ty+18+16*i,v,12,400,GRAY)
 for i,n in enumerate(reversed(logos)):q+=badge(x+w-19-i*28,y,n,s)
 return q
def boundary(x,y,w,h,title):return rect(x,y,w,h,'none','#8c959f',1.1,24,'stroke-dasharray="4 4"')+text(x+16,y+23,title,13,400,GRAY,'start')
def edge(pts,label=None,lx=0,ly=0,bi=False,cls='flow'):
 d='M'+' L'.join(f'{x},{y}' for x,y in pts); q=f'<path class="{cls}" d="{d}" fill="none" stroke="{GRAY}" stroke-width="1.3" marker-end="url(#arr)"'+(' marker-start="url(#arr)"' if bi else '')+'/>'
 if label:q+=text(lx,ly,label,11.5,400,GRAY)
 return q
def pulse(pts,c,shift,t):
 d='M'+' L'.join(f'{x},{y}' for x,y in pts)
 if t is None:return f'<circle r="5" fill="{c}" stroke="white" stroke-width="1.4" opacity="0"><animateMotion path="{d}" dur="6.4s" begin="{shift-6.4}s" repeatCount="indefinite"/><animate attributeName="opacity" values="0;1;1;0" keyTimes="0;.05;.92;1" dur="6.4s" begin="{shift-6.4}s" repeatCount="indefinite"/></circle>'
 v=((t-shift)/T)%1; ls=[math.dist(a,b) for a,b in zip(pts,pts[1:])]; z=v*sum(ls)
 for a,b,L in zip(pts,pts[1:],ls):
  if z<=L:
   x,y=(a[0]+(b[0]-a[0])*z/L,a[1]+(b[1]-a[1])*z/L);break
  z-=L
 else:x,y=pts[-1]
 return f'<circle cx="{x:.2f}" cy="{y:.2f}" r="5" fill="{c}" stroke="white" stroke-width="1.4" opacity="{min(1,v/.05,(1-v)/.08):.2f}"/>'
def draw(t=None):
 style='.flow{stroke-dasharray:6 4;animation:run .8s linear infinite}@keyframes run{to{stroke-dashoffset:-10}}' if t is None else f'.flow{{stroke-dasharray:6 4;stroke-dashoffset:{-10*((t/.8)%1):.3f}}}'
 a=[f'<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" width="{W}" height="{H}" viewBox="0 0 {W} {H}" font-family="Arial, Noto Sans, sans-serif"><title>VeyraMail - Kiến trúc tổng thể</title><defs><marker id="arr" viewBox="0 0 10 10" refX="9" refY="5" markerWidth="7" markerHeight="7" orient="auto-start-reverse"><path d="M0 0 L10 5 L0 10 Z" fill="{GRAY}"/></marker><style>{style}</style></defs>']; A=a.append
 A(rect(.5,.5,W-1,H-1,'white','#d0d7de',1,12))
 A(f'<g transform="translate(26 25) scale(1.4)">{icon("veyra")}</g>');A(text(80,44,'VeyraMail',20,700,INK,'start'));A(text(80,64,'Kiến trúc triển khai',13,400,GRAY,'start'))

 # Cloudflare Edge is external; the connector is a host process, NOT a Compose service.
 A(boundary(20,300,255,460,'Máy người dùng'))
 A(boundary(415,24,905,796,'VPS · môi trường triển khai'))
 A(boundary(435,164,865,636,'Mạng nội bộ Docker Compose'))
 A(badge(1274,164,'docker','#8c959f',15))
 A(rect(455,202,825,449,'#f6f9ff',r=18))
 A(text(1265,224,'MAIL SERVER · CONTAINER mail-server',11.5,600,'#6c8ebf','end','letter-spacing=".6"'))
 A(boundary(1425,300,235,404,'Dịch vụ Google bên ngoài'))
 E=lambda pts,*args,**kwargs:A(edge(pts,*args,**kwargs))

 # Traffic is bidirectional on an outbound tunnel established by cloudflared.
 # Use the real production route, without an optional direct/DNS shortcut.
 E([(145,345),(145,190)],bi=True); A(text(157,264,'HTTPS :443',11.5,400,GRAY,'start'))
 E([(250,151),(333,151),(333,112),(475,112)],'Tunnel HTTP/2',354,87,True)
 A(text(354,103,'TCP :7844 · IPv4',11.5,400,GRAY))
 E([(720,146),(720,240)],bi=True)
 A(text(735,181,'HTTPS origin',11.5,400,GRAY,'start'))
 A(text(735,197,'127.0.0.1:8443',11.5,400,GRAY,'start'))
 E([(475,263),(465,263),(465,449),(475,449)])

 # Client-side work and storage.
 E([(145,465),(145,515)]); A(text(157,495,'Tác vụ bất đồng bộ',11.5,400,GRAY,'start'))
 E([(145,582),(145,634)]); A(text(157,612,'Lưu tệp đã kiểm tra',11.5,400,GRAY,'start'))

 # Logical request dispatch inside the backend.
 E([(705,449),(748,449)]); E([(978,449),(1021,449)])
 E([(863,489),(863,543)]); A(text(875,516,'Quản lý tài khoản',11.5,400,GRAY,'start'))
 E([(1136,489),(1136,543)]); A(text(1148,516,'Lấy token khi cần',11.5,400,GRAY,'start'))
 E([(1040,489),(1040,533),(930,533),(930,543)])
 E([(863,617),(863,715)],bi=True); A(text(875,697,'JPA · SQL :3306',11.5,400,GRAY,'start'))
 E([(1136,617),(1136,690),(995,690),(995,745),(978,745)],bi=True)

 # Gmail traffic is handled by the backend, not by the Cloudflare tunnel.
 E([(1251,435),(1345,435),(1345,374),(1445,374)],'IMAPS :993',1396,361,True)
 E([(1251,463),(1375,463),(1375,480),(1445,480)],'SMTP :587',1396,447,True)
 E([(1251,588),(1445,588)],'HTTPS :443',1350,575,True)

 # Animated dots follow only real, connected routes, hidden beneath nodes.
 incoming=[(145,405),(145,151),(333,151),(333,112),(720,112),(720,263),(465,263),(465,449),(590,449),(863,449)]
 A(pulse(incoming+[(1136,449),(1136,435),(1345,435),(1345,374),(1548,374)],'#d79b00',0,t))
 A(pulse(incoming+[(863,580),(863,745)],'#b85450',2.13,t))
 A(pulse(incoming+[(1136,449),(1136,463),(1375,463),(1375,480),(1548,480)],'#3d8b7d',4.26,t))

 A(box(40,112,210,78,'ops','Cloudflare Edge',('veyramail.lethinh.tech','Reverse proxy HTTPS'),False,('cloudflare',)))
 A(box(475,78,270,68,'ops','cloudflared',('systemd trên VPS host','Chủ động mở tunnel outbound'),False))
 A(box(40,345,210,120,'app','Mail Client',('Java 21 Swing + Java2D','HttpClient · TLS','Người dùng / Quản trị viên'),True,('veyra',)))
 A(box(40,515,210,67,'proc','Nghiệp vụ tại máy',('SwingWorker · UI sáng/tối',),True))
 A(box(40,634,210,85,'data','Tệp đính kèm',('Downloads/MailManager','SHA-256 · chống ghi đè'),True,('folder',)))
 A(text(145,742,'Lưu tại máy người dùng',11.5,400,GRAY,extra='font-style="italic"'))

 A(rect(475,240,776,46,*C['app'],2.2,8));A(text(863,260,'Mail Server',16,600));A(text(863,277,'Spring Boot 3.3.5 · Java 21 · Tomcat HTTPS :8443',12,400,GRAY));A(badge(1232,240,'spring',C['app'][1]));A(badge(1204,240,'java',C['app'][1]))
 A(box(475,313,230,77,'id','Định danh & phân quyền',('Đăng nhập, JWT, RBAC','Google OAuth2 / PKCE'),True))
 A(box(748,313,230,77,'proc','Quản lý hộp thư',('Tìm kiếm, đọc, gửi, xóa','Nhiều tài khoản Gmail'),True))
 A(box(1021,313,230,77,'trust','An toàn dữ liệu',('AES-256-GCM, chống IDOR','Audit, giới hạn tần suất'),True))
 A(box(475,409,230,80,'gw','Spring Security',('JWT HS256 · RBAC','Kiểm tra quyền truy cập'),True,('shield',)))
 A(box(748,409,230,80,'app','REST Controller',('/api/auth · /api/mails','/api/gmail-accounts'),True))
 A(box(1021,409,230,80,'proc','Mail Service',('Jakarta Mail / Angus','IMAPS Pool · SMTP'),True))
 # The folder cache is internal to MailService, not a Gmail-account-service hop.
 A(box(475,543,230,74,'perf','Caffeine Cache',('Mail Service · RAM','Folder TTL 120 giây')))
 A(box(748,543,230,74,'id','Gmail Account / JPA',('Quản lý tài khoản & quyền',),True))
 A(box(1021,543,230,74,'trust','OAuth2 Service',('PKCE · refresh / access token',),True))
 A(text(475,638,'Virtual Threads · Resilience4j Retry · Jsoup Safelist',12,400,GRAY,'start','font-style="italic"'))

 A(text(1260,684,'TẦNG LƯU TRỮ',11.5,600,'#8c959f','end','letter-spacing=".6"'))
 A(box(748,715,230,60,'data','MySQL 8.0',('mysql:3306 · Flyway V1–V10',),False,('mysql',)))
 A(text(590,729,'Dữ liệu nghiệp vụ',12,600,GRAY));A(text(590,749,'User · Gmail accounts · Audit',11.5,400,GRAY));A(text(590,767,'Không lưu nội dung email',11.5,400,GRAY))

 A(box(1445,337,195,74,'user','Gmail IMAP',('imap.gmail.com','Nhận / đọc / tìm kiếm'),False,('gmail',)))
 A(box(1445,443,195,74,'user','Gmail SMTP',('smtp.gmail.com','Gửi email · STARTTLS'),False,('gmail',)))
 A(box(1445,543,195,90,'user','Google OAuth2',('accounts.google.com','oauth2.googleapis.com','Xác minh Gmail profile'),False,('google',)))
 A(text(1542,660,'Thao tác thư qua IMAP/SMTP',11.5,400,GRAY,extra='font-style="italic"'))
 A(text(1542,678,'Gmail REST: xác minh profile',11.5,400,GRAY,extra='font-style="italic"'))

 lx=26;ly=846
 for k,label in [('app','Ứng dụng'),('id','Định danh'),('proc','Nghiệp vụ'),('data','Dữ liệu'),('perf','Hiệu năng'),('trust','Bảo mật'),('gw','Cổng truy cập'),('ops','Hạ tầng')]:
  f,s=C[k];A(rect(lx,ly,16,12,f,s,1,3));A(text(lx+22,ly+10,label,12,400,GRAY,'start'));lx+=32+len(label)*7.3
 A(text(26,882,'Viền đậm: mã của nhóm · viền mảnh: thành phần hỗ trợ / dịch vụ bên ngoài',12,400,GRAY,'start'))
 A(circ(770,878,5,'#d79b00','white',1.4));A(text(783,882,'Chấm sáng: mô phỏng luồng yêu cầu',12,400,GRAY,'start'))
 A('</svg>');return '\n'.join(a)
def optimize_gif(path):
 import numpy as np
 from PIL import ImageChops
 with Image.open(path) as im:
  base=im.convert('RGB').quantize(colors=255,method=Image.Quantize.MEDIANCUT,dither=Image.Dither.NONE)
  pal=(base.getpalette()+[0]*768)[:768];pal[765:768]=[1,2,3];base.putpalette(pal)
  frames=[]
  for i in range(im.n_frames):
   im.seek(i);frames.append(im.convert('RGB').quantize(palette=base,dither=Image.Dither.NONE))
 out=[frames[0]];prev=np.asarray(frames[0])
 for frame in frames[1:]:
  a=np.array(frame);same=(a==prev);prev=a.copy();a[same]=255
  f=Image.fromarray(a,mode='P');f.putpalette(pal);out.append(f)
 q=path.with_name('optimized.gif');out[0].save(q,save_all=True,append_images=out[1:],duration=80,loop=0,transparency=255,disposal=1,optimize=False)
 with Image.open(q) as check:
  valid=check.n_frames==len(frames) and all((check.seek(i) or ImageChops.difference(check.convert('RGB'),frames[i].convert('RGB')).getbbox() is None) for i in range(len(frames)))
 # Close both GIF file handles before replacing or deleting on Windows.
 if valid and q.stat().st_size<path.stat().st_size:q.replace(path)
 else:q.unlink()
def render_frames(frames):
 """Rasterize all frames with one browser when native Cairo is unavailable."""
 if cairosvg is not None:
  for t,path in frames:
   cairosvg.svg2png(bytestring=draw(t).encode('utf8'),write_to=str(path))
  return
 from playwright.sync_api import sync_playwright
 with sync_playwright() as pw:
  browser=pw.chromium.launch(channel='chrome',headless=True)
  try:
   page=browser.new_page(viewport={'width':W,'height':H},device_scale_factor=1)
   for t,path in frames:
    page.set_content('<!doctype html><html><head><meta charset="utf-8"><style>html,body{margin:0;overflow:hidden}svg{display:block}</style></head><body>'+draw(t)+'</body></html>')
    page.evaluate('document.fonts.ready')
    page.screenshot(path=str(path),animations='disabled')
  finally:
   browser.close()
def main():
 (D/'kien-truc-tong-the.svg').write_text(draw(),encoding='utf8')
 with tempfile.TemporaryDirectory() as td:
  f=Path(td)
  render_frames([(1.8,D/'preview.png')]+[(i*.08,f/f'{i:03}.png') for i in range(80)])
  subprocess.run(['ffmpeg','-v','error','-y','-framerate','12.5','-i',str(f/'%03d.png'),'-vf','palettegen=stats_mode=full','-threads','1',str(f/'palette.png')],check=True)
  subprocess.run(['ffmpeg','-v','error','-y','-framerate','12.5','-i',str(f/'%03d.png'),'-i',str(f/'palette.png'),'-lavfi','[0][1]paletteuse=dither=none:diff_mode=rectangle','-loop','0',str(D/'kien-truc-tong-the.gif')],check=True)
 optimize_gif(D/'kien-truc-tong-the.gif')
if __name__=='__main__':main()
