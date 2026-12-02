"""Validate mod hullmod preload sprites against supplied game bytes; no game startup."""
from pathlib import Path
import argparse,csv,io,json,zipfile,hashlib,sys
from PIL import Image
p=argparse.ArgumentParser();p.add_argument('--game-zip',required=True,type=Path);p.add_argument('--root',type=Path,default=Path(__file__).resolve().parents[1]);p.add_argument('--report',type=Path);a=p.parse_args();checks=[]
with zipfile.ZipFile(a.game_zip) as z:
 names=set(z.namelist())
 for row in csv.DictReader((a.root/'data/hullmods/hull_mods.csv').open(encoding='utf-8-sig',newline='')):
  sprite=row.get('sprite','').strip();local=a.root/sprite;native='starsector-core/'+sprite;data=None
  if local.is_file():data=local.read_bytes()
  elif native in names:data=z.read(native)
  item={'id':row['id'],'sprite':sprite,'found':data is not None}
  if data is not None:
   try:
    with Image.open(io.BytesIO(data)) as im:im.load();item['image_size']=list(im.size);item['image_decodes']=True
    item['sha256']=hashlib.sha256(data).hexdigest()
   except Exception as ex:item['image_decodes']=False;item['error']=str(ex)
  checks.append(item)
result={'passed':bool(checks) and all(c['found'] and c.get('image_decodes',False) for c in checks),'checks':checks,'windows_game_launch_performed':False}
text=json.dumps(result,ensure_ascii=False,indent=2)+'\n'
if a.report:a.report.write_text(text)
print(text);sys.exit(0 if result['passed'] else 1)
