import React, {useEffect, useRef, useState} from 'react';

import {drawStar, observeVisibility, visibilityLoop} from '../../lib/ambient.js';
import {features,urls} from '../../data/site.js';
import NetworkIcon from '../../components/NetworkIcon.jsx';
const iconSets=[['tuning','dns','auto','saving'],['merge','speed','pause','boot']];
const plans=features.panels.slice(0,2).map((p,index)=>({name:p.kicker,title:p.title,paragraphs:[p.body],icons:iconSets[index],features:p.points}));

function Starfield(){
 const ref=useRef(null);
 useEffect(()=>{
  const canvas=ref.current, ctx=canvas.getContext('2d');let w=0,h=0,seed=73;const rand=()=>{seed=(seed*16807)%2147483647;return (seed-1)/2147483646};
  const layers=[120,90,60].map((count,l)=>Array.from({length:count},()=>({u:rand(),v:rand(),r:.6+l*.2+rand()*(.8+l*.2),blue:rand()>.8})));
  let mx=0,my=0,x=0,y=0,hasPointer=false,last=performance.now(),elapsed=0;
  const resize=()=>{w=canvas.parentElement.clientWidth;h=canvas.parentElement.clientHeight;canvas.width=w;canvas.height=h};resize();
  const observer=new ResizeObserver(resize);observer.observe(canvas.parentElement);
  const move=e=>{if(innerWidth<992)return;mx=(e.clientX/w-.5);my=((e.clientY+800)/(4003)-.5);hasPointer=true};
  window.addEventListener('pointermove',move);
  const draw=now=>{const dt=Math.min(50,now-last);last=now;elapsed+=dt;x+=(mx-x)*(1-Math.exp(-dt/130));y+=(my-y)*(1-Math.exp(-dt/130));ctx.clearRect(0,0,w,h);
   layers.forEach((stars,l)=>{const depth=(l+1)*6;const drift=(1-Math.abs((elapsed/20000)%2-1));const dx=innerWidth<992?0:hasPointer?x*depth:drift*(l+1)*2;const dy=innerWidth<992?0:hasPointer?y*depth:drift*(l+1);stars.forEach(s=>{let sy=s.v*4003-800;if(sy< -10||sy>h+10)return;drawStar(ctx,s.u*w+dx,sy+dy,s.r,s.blue?'#bfe8ff':'rgba(250,245,245,.45)');});});};const stopLoop=visibilityLoop(canvas,draw);return()=>{stopLoop();observer.disconnect();window.removeEventListener('pointermove',move)};
 },[]);
 return <canvas className="starfield" ref={ref} aria-hidden="true"/>;
}
function Planet(){
 const ref=useRef(null);
 useEffect(()=>{const video=ref.current;let virtual=0, from=0, target=0,start=0,visible=true;
  const goal=()=>innerWidth<992?0:Math.max(0,Math.min(video.duration||0,((innerHeight-video.getBoundingClientRect().top+virtual)/(innerHeight+video.clientHeight))*(video.duration||0)));
  const update=()=>{if(!visible)return;from=video.currentTime;target=goal();start=performance.now()};
  const loaded=()=>{target=goal();video.currentTime=target;from=target};
  const wheel=e=>{if(document.documentElement.scrollHeight<=innerHeight){virtual=Math.max(-innerHeight,Math.min(480,virtual+e.deltaY));update()}};
  const tick=t=>{if(video.readyState>=3&&Number.isFinite(target)){let p=Math.min(1,(t-start)/2000);let value=from+(target-from)*(1-Math.pow(1-p,3));if(Math.abs(video.currentTime-value)>.006)video.currentTime=value;}};
  const stopLoop=visibilityLoop(video,tick);const stopVisibility=observeVisibility(video,value=>{visible=value;if(value)update()});
  video.addEventListener('loadeddata',loaded);window.addEventListener('scroll',update,{passive:true});window.addEventListener('wheel',wheel,{passive:true});window.addEventListener('resize',update);
  return()=>{stopLoop();stopVisibility();video.removeEventListener('loadeddata',loaded);window.removeEventListener('scroll',update);window.removeEventListener('wheel',wheel);window.removeEventListener('resize',update)};
 },[]);
  return <div className="planet"><video ref={ref} src="img/planet.mp4" muted playsInline preload="auto" aria-hidden="true"/></div>
}
export default function App(){
 const [active,setActive]=useState(0),[fading,setFading]=useState(false);const timer=useRef();const tabs=useRef([]);
 const choose=i=>{if(i===active||fading)return;setFading(true);clearTimeout(timer.current);timer.current=setTimeout(()=>{setActive(i);setFading(false)},100)};
 useEffect(()=>()=>clearTimeout(timer.current),[]);
 const plan=plans[active];
  return <div><section className="plans-section" aria-labelledby="network-title"><Starfield/><div className="container"><Planet/><h1 id="network-title">From one-tap presets to kernel-level tuning.</h1><div className="glass"><div className="tab-menu" role="tablist" aria-label="PingPimp features">{plans.map((p,i)=><button key={p.name} ref={e=>tabs.current[i]=e} className={active===i?'tab active':'tab'} role="tab" id={'tab-'+p.name} aria-controls="plan-panel" aria-selected={active===i} tabIndex={active===i?0:-1} onClick={()=>choose(i)} onKeyDown={e=>{if(['ArrowLeft','ArrowRight','Home','End'].includes(e.key)){e.preventDefault();const next=e.key==='Home'?0:e.key==='End'?1:1-active;choose(next);tabs.current[next].focus()}}}>{p.name}</button>)}</div><div key={active} id="plan-panel" className={'panel '+(fading?'leaving':'entering')} role="tabpanel" aria-labelledby={'tab-'+plan.name}><div className="copy"><h2>{plan.title}</h2><div className="description">{plan.paragraphs.map(t=><p key={t}>{t}</p>)}</div><a className="pricing" href={urls.repo}><span>View source</span><i/></a></div><div className="features">{plan.features.map((t,i)=><div className="feature" key={t}><NetworkIcon name={plan.icons[i]}/><p>{t}</p></div>)}</div></div></div></div></section></div>
}
