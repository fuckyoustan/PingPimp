import React, {useEffect,useRef} from 'react';
import {hero,urls} from '../../data/site.js';
import './style.css';

function Starfield({host}) {
  const root=useRef(null);
  useEffect(()=>{
    const layers=[...root.current.children];
    let frame,interacted=false,started=performance.now();
    const positions=layers.map(()=>({x:0,y:0,fromX:0,fromY:0,tx:0,ty:0,t:0}));
    const stars=layers.map((_,i)=>Array.from({length:[120,90,60][i]},()=>({u:Math.random(),v:Math.random(),r:[.6,.8,1][i]+Math.random()*[.8,1,1.2][i],blue:Math.random()>=.8})));
    function draw(){const w=host.current.clientWidth,h=host.current.clientHeight;layers.forEach((canvas,i)=>{canvas.width=w;canvas.height=h;const ctx=canvas.getContext('2d');ctx.shadowBlur=8;ctx.shadowColor='rgba(190,230,255,.35)';for(const s of stars[i]){ctx.beginPath();ctx.arc(s.u*w,s.v*h,s.r,0,Math.PI*2);ctx.fillStyle=s.blue?'#bfe8ff':'rgba(250,245,245,.45)';ctx.fill();}ctx.shadowBlur=0;for(let j=0;j<Math.max(4,Math.floor(stars[i].length*.05));j++){const x=Math.random()*w,y=Math.random()*h,r=(.6+Math.random()*1.8)*2.2,g=ctx.createRadialGradient(x,y,0,x,y,r);g.addColorStop(0,'rgba(255,255,255,.6)');g.addColorStop(.5,'rgba(160,220,255,.35)');g.addColorStop(1,'transparent');ctx.fillStyle=g;ctx.beginPath();ctx.arc(x,y,r,0,Math.PI*2);ctx.fill();}});}
    function move(e){if(innerWidth<992)return;interacted=true;const r=host.current.getBoundingClientRect();positions.forEach((p,i)=>{p.fromX=p.x;p.fromY=p.y;p.tx=((e.clientX-r.left)/r.width-.5)*(i+1)*6;p.ty=((e.clientY-r.top)/r.height-.5)*(i+1)*6;p.t=performance.now();});}
    function tick(now){positions.forEach((p,i)=>{if(innerWidth<992){p.x=p.y=0;}else if(!interacted){const phase=((now-started)/20000)%2;const f=phase<=1?phase:2-phase;p.x=(i+1)*2*f;p.y=(i+1)*f;}else{const q=Math.min(1,(now-p.t)/600),ease=1-(1-q)**2;p.x=p.fromX+(p.tx-p.fromX)*ease;p.y=p.fromY+(p.ty-p.fromY)*ease;}layers[i].style.transform=`translate(${p.x}px,${p.y}px)`;});frame=requestAnimationFrame(tick);}
    draw();frame=requestAnimationFrame(tick);host.current.addEventListener('pointermove',move);const observer=new ResizeObserver(draw);observer.observe(host.current);
    return()=>{cancelAnimationFrame(frame);observer.disconnect();host.current?.removeEventListener('pointermove',move);};
  },[]);
  return <div className="stars" ref={root} aria-hidden="true"><canvas/><canvas/><canvas/></div>;
}

export default function App(){
  const root=useRef(null);let index=0;
  return <div><section className="hero" ref={root} aria-label="PingPimp network tuning app"><Starfield host={root}/><div className="container"><div className="hero-grid"><div className="content"><h1 aria-label="Stop blaming lag. Take control of your connection.">{'Stop blaming lag'.split(' ').map((word,i)=><React.Fragment key={i}><span className="word" aria-hidden="true">{[...word].map((letter,j)=><span className="letter" key={j} style={{animationDelay:`${.7+index++*.04}s`}}>{letter}</span>)}</span>{' '}</React.Fragment>)}</h1><p className="description">{hero.lead}</p><div className="hero-actions"><a className="cta" href={urls.releases}><span>{hero.cta.primary}</span><i aria-hidden="true"/></a><a className="source-link" href={urls.repo}>{hero.cta.secondary}</a></div><div className="compliance"><svg viewBox="0 0 10 11" fill="none" aria-hidden="true"><path d="M2.4 5V3a2.5 2.5 0 0 1 5 0v2M1.4 5h7a1 1 0 0 1 1 1v3.5a1 1 0 0 1-1 1h-7a1 1 0 0 1-1-1V6a1 1 0 0 1 1-1Z" stroke="currentColor" strokeWidth=".85"/></svg><span>Open source &nbsp;| &nbsp;MIT license &nbsp;| &nbsp;Android 8.0+</span></div></div><div className="art" aria-label="PingPimp app screens">{hero.phones.map(phone=><div className={`phone android-frame ${phone.cls}`} key={phone.file}><img src={phone.file} alt={phone.alt} width="720" height="1589" fetchPriority={phone.fetch}/></div>)}</div></div></div></section></div>
}
