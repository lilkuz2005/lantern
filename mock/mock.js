// Fake CC2 for tests: MQTT broker + camera + discovery, following the published protocol notes.
const fs=require('fs'),net=require('net'),http=require('http'),dgram=require('dgram');
const SN='MOCKSN0001',CODE='Ab3dEf',MODE=process.env.MODE||'';
const REAL=!!process.env.REAL; // real ports, for the emulator
const crypto=require('crypto');
const aedes=require('aedes')();
aedes.authenticate=(c,u,p,cb)=>{const ok=u==='elegoo'&&String(p)===CODE;const e=new Error('auth');e.returnCode=5;cb(ok?null:e,ok)};
net.createServer(aedes.handle).listen(REAL?1883:21883);
const pub=(t,o)=>aedes.publish({topic:t,payload:JSON.stringify(o),qos:0});
const reg=new Set();let layer=112,seq=0,last=[];
const past=[];const done=r=>{if(S.file)past.unshift({task_id:'n'+Date.now(),task_name:S.file,begin_time:1798300000+past.length*9000,end_time:1798300000+past.length*9000+900,task_status:r,time_lapse_video_status:0,time_lapse_video_url:''})};
const S={st:MODE==='idle'?1:2,sub:MODE==='idle'?0:2075,file:MODE==='idle'?'':'Benchy_PLA_0.2.gcode',noz:220,bed:60,fan:255,aux_fan:127,box_fan:0,led:1,mode:1};
const push=()=>pub(`elegoo/${SN}/api_status`,{id:++seq,method:6000,result:full()});
const ok={error_code:0},bad={error_code:1003},none={error_code:1010};
const int=(v,a,b)=>Number.isInteger(v)&&v>=a&&v<=b;
const keys=(p,...k)=>Object.keys(p).sort().join()===k.sort().join();
const full=()=>({error_code:0,machine_status:{status:S.st,sub_status:S.sub,exception_status:[],progress:S.file?45:0},
 print_status:{filename:S.file,uuid:'u',current_layer:layer,print_duration:1980,remaining_time_sec:2460},
 extruder:{temperature:219.8,target:S.noz},heater_bed:{temperature:59.7,target:S.bed},ztemperature_sensor:{temperature:33.1},
 fans:{fan:{speed:S.fan},aux_fan:{speed:S.aux_fan},box_fan:{speed:S.box_fan}},led:{status:S.led},gcode_move_inf:{x:1,y:2,z:22.4,e:S.e||0,speed:S.v||9019,speed_mode:S.mode}});
const names=['Benchy_PLA_0.2','Phone stand v3','Cable clip x12','Calibration cube'];
let files=names.map((n,i)=>({filename:n+'.gcode',size:4e6*(i+1),layer:240-i*30,print_time:4440+i*1500,total_filament_used:12.4+i*9,type:'file',color_map:[{t:0,color:'#FF9628',name:'PLA'}].concat(i==1?[{t:1,color:'#2850DF',name:'PLA'}]:[])}));
for(let i=0;i<130;i++)files.push({filename:`Part ${String(i).padStart(3,'0')}.gcode`,size:9e5,type:'file'});
const tray=(i,c,n,s)=>({tray_id:i,filament_color:c,filament_type:'PLA',filament_name:n,status:s});
const H={1001:()=>({error_code:0,hostname:'Centauri Carbon 2',machine_model:'Centauri Carbon 2',sn:SN,mac:'AA:BB:CC:DD:EE:FF',software_version:{ota_version:'02.02.00.03'}}),1002:full,1042:()=>({error_code:0}),
 1044:p=>p.storage_media!=='local'?{error_code:1002}:({error_code:0,offset:p.offset,total:files.length,file_list:files.slice(p.offset,p.offset+p.limit)}),
 1045:p=>names.some(n=>p.file_name===n+'.gcode')?{error_code:0,thumbnail:fs.readFileSync(__dirname+'/t.png').toString('base64')}:{error_code:1003},
 1046:p=>({error_code:0,filename:p.filename,layer:(files.find(f=>f.filename===p.filename)||{}).layer||240}),
 1020:p=>{ if(S.file)return{error_code:1009}; const c=p.config; if(!keys(p,'storage_media','filename','config')||!keys(c,'slot_map','printer_check','delay_video')||typeof c.printer_check!=='boolean'||typeof c.delay_video!=='boolean')return bad;
  if(!files.some(f=>f.filename===p.filename))return bad; if(!c.slot_map.every(m=>keys(m,'t','canvas_id','tray_id')&&int(m.tray_id,0,3)))return bad; Object.assign(S,{st:2,sub:1405,file:p.filename});layer=process.env.SLOW?40:112;setTimeout(()=>{S.sub=2075;push()},1500);push();return ok},
 1021:()=>{if(!S.file)return none;S.sub=2501;push();setTimeout(()=>{S.sub=2502;push()},700);return ok},
 1022:()=>{if(!S.file)return none;done(2);S.sub=2504;push();setTimeout(()=>{S.st=1;S.sub=0;S.file='';push()},1500);return ok},
 1023:()=>{if(S.sub!==2502)return none;S.sub=2401;push();setTimeout(()=>{S.sub=2075;push()},1500);return null}, // real printers stay silent here
 1028:p=>{for(const k in p)if(!['extruder','heater_bed'].includes(k)||!int(p[k],0,k==='extruder'?300:110))return bad;if('extruder'in p)S.noz=p.extruder;if('heater_bed'in p)S.bed=p.heater_bed;return ok},
 1029:p=>{if(!keys(p,'power')||!int(p.power,0,1))return bad;S.led=p.power;return ok},
 1030:p=>{for(const k in p){if(!['fan','aux_fan','box_fan'].includes(k)||!int(p[k],0,255))return bad;S[k]=p[k]}return ok},
 1031:p=>{if(!S.file)return none;if(!int(p.mode,0,3))return bad;S.mode=p.mode;return ok},
 1036:()=>{const r=({error_code:0,total:3,history_task_list:[{task_id:'a',task_name:'Cable clip x12.gcode',begin_time:1798200000,end_time:1798207440,task_status:1,time_lapse_video_status:2,time_lapse_video_url:'video/Cable clip x12.mp4'},{task_id:'b',task_name:'Phone stand v3.gcode',begin_time:1798220000,end_time:1798222000,task_status:2,time_lapse_video_status:0,time_lapse_video_url:''},{task_id:'c',task_name:'Calibration cube.gcode',begin_time:1798230000,end_time:1798234000,task_status:1,time_lapse_video_status:1,time_lapse_video_url:'picture/Calibration cube20261225'}]});r.history_task_list=[...past,...r.history_task_list];r.total=r.history_task_list.length;return r},
 1047:p=>{if(!keys(p,'storage_media','file_path')||!Array.isArray(p.file_path))return bad;files=files.filter(f=>!p.file_path.includes(f.filename));return ok},
 1051:p=>/^picture\//.test(p.url)?ok:bad,
 1048:()=>process.env.NODISK?{error_code:1001}:({error_code:0,total_bytes:31021039616,used_bytes:2347827200}),
 2005:()=>({error_code:0,canvas_info:{active_tray_id:0,canvas_list:[{canvas_id:0,connected:1,tray_list:[tray(0,'#FF9628','PLA Basic',2),tray(1,'#FFFFFF','PLA Basic',1),tray(2,'#2850DF','PLA Silk',1),tray(3,'','',0)]}]}})};
aedes.on('publish',(pk,cl)=>{ if(!cl)return; let j;try{j=JSON.parse(pk.payload)}catch{return}
 const t=pk.topic.split('/'); if(t[1]!==SN)return;
 if(t[2]==='api_register'){const e=MODE==='full'?'too many clients':'ok';if(e==='ok')reg.add(j.client_id);return pub(`elegoo/${SN}/${j.request_id}/register_response`,{client_id:j.client_id,error:e})}
 if(t[3]!=='api_request'||!reg.has(t[2]))return;
 const out=`elegoo/${SN}/${t[2]}/api_response`;
 if(j.type==='PING')return pub(out,{type:'PONG'});
 console.log('REQ',j.method,JSON.stringify(j.params));
 const now=Date.now();last=last.filter(x=>now-x<800);last.push(now); if(last.length>=3){console.log('BURST dropped');return}
 if(MODE==='deaf'&&[1021,1022,1020].includes(j.method))return;
 if(MODE==='lossy'&&j.method===1029&&!S.lost){S.lost=1;return}
 const res=(H[j.method]||(()=>({error_code:1001})))(j.params);if(res)pub(out,{id:j.id,method:j.method,result:res})});
setInterval(()=>{layer=layer<(files.find(f=>f.filename===S.file)||{layer:240}).layer-1?layer+1:112;pub(`elegoo/${SN}/api_status`,{id:++seq,method:6000,result:{print_status:{current_layer:S.file?layer:0}}})},process.env.SLOW?4000:1000);
if(MODE!=='noudp'){const u=dgram.createSocket('udp4');u.on('message',(m,r)=>u.send(JSON.stringify({id:0,result:{sn:SN,host_name:'x',token_status:1,lan_status:1}}),r.port,r.address));u.bind(REAL?52700:25270);}
// Upload: 1 MB pieces, in order, all on ONE connection, checksum at the end. As strict as the real printer is reported to be.
let up=null;http.createServer((q,s)=>{const u=new URL(q.url,'http://x');
 const say=(o,c=200)=>{const b=JSON.stringify(o);s.writeHead(c,{'Content-Type':'application/json','Content-Length':b.length});s.end(b)};
 if(u.pathname==='/upload'&&q.method==='PUT'){const h=q.headers,bufs=[];q.on('data',d=>bufs.push(d));q.on('end',()=>{const b=Buffer.concat(bufs);
  if(h['x-token']!==CODE)return say({},401);const m=/^bytes (\d+)-(\d+)\/(\d+)$/.exec(h['content-range']);if(!m||+m[2]-+m[1]+1!==b.length||b.length>1048576)return say(bad);
  if(m[1]==='0')up={sock:q.socket,parts:[],n:0};if(!up||up.sock!==q.socket)return say({},429);if(up.n!==+m[1])return say({error_code:9000});
  up.parts.push(b);up.n+=b.length;if(up.n===+m[3]){const all=Buffer.concat(up.parts);if(MODE==='corrupt'||crypto.createHash('md5').update(all).digest('hex')!==h['x-file-md5'])return say({error_code:9004});
   files.push({filename:Buffer.from(h['x-file-name'],'latin1').toString(),size:all.length,create_time:1798290000,layer:(all.toString('latin1').match(/^;LAYER_CHANGE/mg)||{length:88}).length,print_time:1800,total_filament_used:7,type:'file',color_map:((all.toString('latin1').match(/; filament_colour = (.*)/)||[,'#2850DF'])[1]).split(';').map((c,t)=>({t,color:c,name:'PLA'}))});console.log('UPLOADED',all.length)}
  say({error_code:0,offset:+m[2]})});return}
 if(u.pathname==='/download'){const g=files.find(f=>f.filename===u.searchParams.get('file_name'));if(g&&u.searchParams.get('X-Token')===CODE){s.writeHead(200,{'Content-Length':g.size});return s.end(Buffer.alloc(g.size,65))}if(u.searchParams.get('X-Token')!==CODE||!u.searchParams.get('file_name').startsWith('video/'))return; s.writeHead(200,{'Content-Type':'video/mp4'});s.write(Buffer.alloc(300000,7));return s.end(Buffer.alloc(5,9))}
 s.statusCode=404;s.end()}).listen(REAL?80:20080);
let cams=0;http.createServer((q,s)=>{if(cams>=1){console.log('CAM second connection!')}cams++;s.writeHead(200,{'Content-Type':'multipart/x-mixed-replace; boundary=--frame_boundary'});let i=0;const h=setInterval(()=>{const b=fs.readFileSync(`${__dirname}/f${i++%12}.jpg`);s.write('--frame_boundary\r\nContent-Type: image/jpeg\r\n'+(MODE==='nolen'?'':`Content-Length: ${b.length}\r\n`)+'\r\n');s.write(b);s.write('\r\n')},REAL?1500:100);q.on('close',()=>{cams--;clearInterval(h)})}).listen(REAL?8080:28080);
console.log('mock up',MODE);
// kill -USR2 finishes the current print, for checking alerts.
process.on('SIGUSR2',()=>{done(1);S.sub=2077;push();setTimeout(()=>{S.st=1;S.sub=0;S.file='';push()},3000)});

if(process.env.MOVE)setInterval(()=>{if(S.sub===2075){const t=Date.now()/1000;S.e=(S.e||0)+3.2+1.6*Math.sin(t/11)+Math.random();S.v=[3000,9000,12000,18000,30000][Math.floor(Math.random()*5)];push()}},process.env.SLOW?4000:1000);
