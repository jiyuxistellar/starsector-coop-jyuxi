"""Build supplementary UI glyphs. The installed game's Latin artwork is copied at runtime."""
import argparse
import hashlib
import math
from pathlib import Path
import re
import unicodedata

from PIL import Image, ImageDraw, ImageFont

ROOT = Path(__file__).resolve().parents[1]
FACES = ('insignia15LTaa', 'insignia17LTaa', 'insignia17LTAaa', 'insignia21LTaa', 'insignia25LTaa',
         'orbitron12condensed','orbitron20aa','orbitron20aabold','orbitron24aa','orbitron24aabold','victor10','victor14')
FIELDS = re.compile(r'([a-zA-Z]+)=("[^"]*"|-?\d+)')

def attributes(line):
    return {name: value.strip('"') for name, value in FIELDS.findall(line)}

def required_characters(extra):
    inputs = list((ROOT/'src/main/java').rglob('*.java'))
    inputs.extend(p for p in (ROOT/'data').rglob('*') if p.is_file())
    extensions = {'.csv', '.json', '.txt', '.java', '.faction', '.skill', '.ship', '.variant',
                  '.person', '.wpn', '.system', '.hullmod'}
    for directory in extra:
        inputs.extend(p for p in directory.rglob('*') if p.is_file() and p.suffix.lower() in extensions)
    wanted = set()
    for path in inputs:
        raw = path.read_text(encoding='utf-8-sig', errors='ignore')
        raw = re.sub(r'\\u([a-fA-F0-9]{4})', lambda m: chr(int(m[1], 16)), raw)
        wanted.update(ord(c) for c in raw if '\u2e80' <= c <= '\u9fff' or '\uff00' <= c <= '\uffef'
                      or '\u2000' <= c <= '\u206f' and unicodedata.category(c).startswith('P')
                      or '\u2190' <= c <= '\u22ff' and unicodedata.category(c) == 'Sm')
    return sorted(wanted)

def create(face, options, required):
    source = (options.game_fonts/(face+'.fnt')).read_text(encoding='utf-8-sig')
    lines = source.splitlines()
    common = attributes(lines[1])
    line_height, base = int(common['lineHeight']), int(common['base'])
    stock_width, stock_height = int(common['scaleW']), int(common['scaleH'])
    stock_page = attributes(lines[2])['file']
    orig = [line for line in lines if line.startswith('char ')]
    missing = sorted(set(required) - {int(attributes(line)['id']) for line in orig})
    cell = line_height+2
    # Pack the unused area to the right of the stock page as well. All dimensions are powers of two.
    def layout(width):
        capacity = (width-stock_width)//cell * (stock_height//cell)
        rows = math.ceil(max(0, len(missing)-capacity)/(width//cell))
        return 1 << (stock_height+rows*cell-1).bit_length(), capacity
    sizes = [(w, *layout(w)) for w in (512,1024,2048) if w >= stock_width]
    width,height,capacity = min((size for size in sizes if size[1] <= 2048),
                                key=lambda size:(size[0]*size[1],abs(size[0]-size[1])))
    alpha = Image.new('L',(width,height))
    pen = ImageDraw.Draw(alpha)
    font = ImageFont.truetype(str(options.cjk),size=line_height-1,index=options.face_index,layout_engine=ImageFont.Layout.BASIC)
    appended = []
    for i,code in enumerate(missing):
        letter = chr(code)
        if i < capacity:
            columns = (width-stock_width)//cell
            x,y = stock_width+(i%columns)*cell+1,(i//columns)*cell+1
        else:
            columns = width//cell
            x,y = ((i-capacity)%columns)*cell+1,stock_height+((i-capacity)//columns)*cell+1
        left,top,right,bottom = font.getbbox(letter,anchor='ls')
        w,h=right-left,bottom-top
        if w>cell-1 or h>cell-1: raise ValueError((face,letter,w,h,cell))
        pen.text((x-left,y-top),letter,font=font,anchor='ls',fill=255)
        # Keep the baseline aligned with the original native dialog's baseline.
        appended.append(f'char id={code} x={x} y={y} width={w} height={h} xoffset={left} '
                        f'yoffset={max(0,min(line_height-h,base+top))} xadvance={round(font.getlength(letter))} page=0 chnl=15')
    page='coop_'+face+'.png'
    image=Image.new('RGBA',alpha.size,'white')
    image.putalpha(alpha)
    image.save(options.output/page,optimize=True)
    lines[1]=re.sub(r'scaleW=\d+',f'scaleW={width}',re.sub(r'scaleH=\d+',f'scaleH={height}',lines[1]))
    lines[2]=f'page id=0 file="{page}"'
    lines[3]=f'chars count={len(orig)+len(appended)}'
    first_kerning=next((i for i,l in enumerate(lines) if l.startswith('kernings ')),len(lines))
    result=lines[:4]+orig+appended+lines[first_kerning:]
    (options.output/(face+'.fnt')).write_text('\n'.join(result)+'\n',encoding='utf-8')
    canonical='\n'.join(line.strip() for line in source.splitlines() if line.strip())
    digest=hashlib.sha256(canonical.encode()).hexdigest()
    return f'{face} {digest} {stock_page} {stock_width} {stock_height} {width} {height}'

if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--game-fonts',type=Path,required=True)
    parser.add_argument('--cjk',type=Path,required=True)
    parser.add_argument('--text-dir',type=Path,action='append',default=[],help='Additional localized mod data for the shipped target release')
    parser.add_argument('--face-index',type=int,default=2,help='Simplified Chinese face in the Noto Sans CJK collection')
    parser.add_argument('--output',type=Path,default=ROOT/'graphics/coop/cjk')
    args=parser.parse_args()
    args.output.mkdir(exist_ok=True,parents=True)
    chars=required_characters(args.text_dir)
    rows=[create(face,args,chars) for face in FACES]
    (args.output/'fonts.txt').write_text('\n'.join(rows)+'\n',encoding='ascii')
    print(f'{len(rows)} native font sizes, {len(chars)} supplementary code points')
