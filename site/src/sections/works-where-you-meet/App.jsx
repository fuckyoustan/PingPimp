import { useEffect, useRef, useState } from 'react';
import NetworkIcon from '../../components/NetworkIcon.jsx';

const apps = [
  {name:'Wi-Fi', icon:'wifi', x:321.296875,y:268.59375,h:40.875, line:[503.85,290.29,674.25,352.31]},
  {name:'Mobile data', icon:'mobile',x:260.578125,y:427.21875,h:45,line:[383.75,449.72,635,480.48]},
  {name:'Ethernet',icon:'ethernet',x:321.296875,y:611.96875,h:40.875,line:[443.62,630.99,670.03,539.52]},
  {name:'DNS',icon:'dns',x:1048.703125,y:204.328125,h:45,line:[1049.38,228.67,789.54,372.70]},
  {name:'TCP',icon:'tcp',x:1042.140625,y:407.5625,h:46.375,line:[1042.43,431.21,823.52,458.08]},
  {name:'Per-app firewall',icon:'firewall',x:992.90625,y:620.8125,h:42.90625,line:[993.56,640.56,783.84,533.71]},
];

function Stars({section}) {
  const layers=useRef([]);
  useEffect(()=>{
    const wrap=section.current;
    let motion=null,frame,offset={x:0,y:0},from={x:0,y:0},target={x:0,y:0},pointerUsed=false;
    const started=performance.now();
    const stars=[120,90,60].map((count,i)=>Array.from({length:count},()=>({u:Math.random(),v:Math.random(),r:[.6,.8,1][i]+Math.random()*[.8,1,1.2][i],blue:Math.random()>.8})));
    const draw=()=>layers.current.forEach((cv,i)=>{
      cv.width=wrap.clientWidth;cv.height=wrap.clientHeight;
      const ctx=cv.getContext('2d');
      ctx.shadowBlur=8;ctx.shadowColor='rgba(190,230,255,.35)';
      stars[i].forEach(s=>{ctx.beginPath();ctx.arc(s.u*cv.width,s.v*cv.height,s.r,0,Math.PI*2);ctx.fillStyle=s.blue?'#bfe8ff':'rgba(250,245,245,.45)';ctx.fill()});
      ctx.shadowBlur=0;
      for(let n=0;n<Math.max(4,Math.floor(stars[i].length*.05));n++){
        const x=Math.random()*cv.width,y=Math.random()*cv.height,r=(.6+Math.random()*1.7)*2.2;
        const g=ctx.createRadialGradient(x,y,0,x,y,r);g.addColorStop(0,'rgba(255,255,255,.6)');g.addColorStop(.5,'rgba(160,220,255,.35)');g.addColorStop(1,'transparent');ctx.fillStyle=g;ctx.beginPath();ctx.arc(x,y,r,0,Math.PI*2);ctx.fill();
      }
    });
    const ro=new ResizeObserver(draw);ro.observe(wrap);
    const move=e=>{
      if(innerWidth<992)return;
      const r=wrap.getBoundingClientRect();pointerUsed=true;from={...offset};
      target={x:((e.clientX-r.left)/r.width-.5)*6,y:((e.clientY-r.top)/r.height-.5)*6};motion=performance.now();
    };
    wrap.addEventListener('pointermove',move);
    const tick=now=>{
      if(innerWidth>=992){
        if(!pointerUsed){const phase=((now-started)/20000)%2,t=phase<1?phase:2-phase;offset={x:2*t,y:t};}
        else if(motion!==null){const t=Math.min(1,(now-motion)/600),ease=1-(1-t)**2;offset={x:from.x+(target.x-from.x)*ease,y:from.y+(target.y-from.y)*ease};}
        layers.current.forEach((cv,i)=>cv.style.transform=`translate3d(${offset.x*(i+1)}px,${offset.y*(i+1)}px,0)`);
      }else layers.current.forEach(cv=>cv.style.transform='none');
      frame=requestAnimationFrame(tick);
    };frame=requestAnimationFrame(tick);
    return()=>{ro.disconnect();cancelAnimationFrame(frame);wrap.removeEventListener('pointermove',move)};
  },[section]);
  return <div className="stars" aria-hidden="true">{[0,1,2].map(i=><canvas key={i} ref={e=>layers.current[i]=e}/>)}</div>;
}

function Scramble(){
   const phrase='Four jobs, one app.';
  const [words,setWords]=useState(phrase.split(' '));
  useEffect(()=>{
    if(matchMedia('(prefers-reduced-motion: reduce)').matches)return;
    const original=phrase.split(' '),start=performance.now();
    const timer=setInterval(()=>{
      const time=performance.now()-start;
      setWords(original.map((word,i)=>{const progress=Math.max(0,Math.min(1,(time-i*15)/1000));return [...word].map((char,n)=>n<Math.floor(progress*word.length)?char:String.fromCharCode(65+Math.floor(Math.random()*26))).join('')}));
      if(time>1100){setWords(original);clearInterval(timer)}
    },80);return()=>clearInterval(timer);
  },[]);
  return <span className="scramble" aria-label={phrase}>{words.join(' ')}</span>;
}

export default function App(){
  const section=useRef(null),diagram=useRef(null);
  const [scale,setScale]=useState(()=>Math.min(1,window.innerWidth/1440));
  const [entered,setEntered]=useState(false);
  const [settled,setSettled]=useState(false);
  useEffect(()=>{if(!entered)return;const id=setTimeout(()=>setSettled(true),2100);return()=>clearTimeout(id)},[entered]);
  const [order]=useState(()=>[0,1,2,3,4,5].sort(()=>Math.random()-.5));
  useEffect(()=>{
    const resize=()=>setScale(window.innerWidth/1440);resize();window.addEventListener('resize',resize);
    const observer=new IntersectionObserver(es=>{if(es.some(e=>e.isIntersecting)){setEntered(true);observer.disconnect()}},{rootMargin:'0px 0px -30% 0px'});observer.observe(diagram.current);
    return()=>{observer.disconnect();window.removeEventListener('resize',resize)};
  },[]);
  return <div><section className="meet-section" ref={section} style={{height:921.40625*scale}} aria-labelledby="section-title">
    <Stars section={section}/>
    <div className="section-layout" style={{transform:`scale(${scale})`}}>
      <header className="section-heading"><p className="eyebrow"><span className="sparkle" aria-hidden="true">✦</span><Scramble/></p><h1 id="section-title">Control your connection</h1></header>
      <div ref={diagram} className={`diagram ${entered?'entered':''} ${settled?'settled':''}`}>
        <div className="grid"><img src="img/network-grid.svg" alt=""/></div>
        <img className="triangle" src="img/network-triangle.svg" alt=""/>
        <div className="central-logo"><img src="img/pingpimp-wordmark.svg" alt="PingPimp"/></div>
        {apps.map((a,i)=>{const [x1,y1,x2,y2]=a.line;return <div className="integration" key={a.name} style={{'--delay':`${order.indexOf(i)*.18}s`}}>
          <svg className="connection" viewBox="0 0 1440 921.40625" aria-hidden="true"><g style={{transformOrigin:`${(x1+x2)/2}px ${(y1+y2)/2}px`}}><line x1={x1} y1={y1} x2={x2} y2={y2}/><circle cx={x1} cy={y1} r="3.6"/><circle cx={x2} cy={y2} r="3.6"/></g></svg>
          <div className="badge" style={{left:a.x,top:a.y,height:a.h}}><NetworkIcon name={a.icon}/><span>{a.name}</span></div>
        </div>})}
      </div>
      <h2 className="closing">Tune TCP and DNS. Merge networks. Block or boost individual apps.</h2>
    </div>
  </section></div>
}
