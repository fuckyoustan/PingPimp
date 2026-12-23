import React, {useEffect, useRef, useState} from 'react';
import {drawStar, visibilityLoop} from '../../lib/ambient.js';

const slides = [
  {image:'img/s2.webp', text:<>Presets you can read,<br/><strong>TCP you can change.</strong></>},
  {image:'img/s3.webp', text:<>Wi-Fi and mobile data,<br/>one connection.</>},
  {image:'img/s4.webp', text:<>Block or boost<br/>one app at a time.</>},
  {image:'img/s6.webp', text:<>Kernel-level tuning<br/>when presets are not enough.</>}
];

// The original star field spans a larger page group. Keeping its virtual height
// preserves the density and pointer depth in this isolated section.
function Stars({section}) {
  const canvases=useRef([]);
  useEffect(()=>{
    const wrap=section.current;
    let width=wrap.clientWidth, started=performance.now(), pointer=null;
    const offsets=[{x:0,y:0},{x:0,y:0},{x:0,y:0}];
    const layers=[{count:120,min:.6,max:1.4},{count:90,min:.8,max:1.8},{count:60,min:1,max:2.2}];
    let seed=23123;
    const random=()=>{seed=(seed*16807)%2147483647;return (seed-1)/2147483646};
    const stars=layers.map(l=>Array.from({length:l.count},()=>({x:random(),y:random(),r:l.min+random()*(l.max-l.min),blue:random()>.8})));
    function paint(){
      width=wrap.clientWidth;
      canvases.current.forEach((canvas,i)=>{
        canvas.width=width;canvas.height=4003;
        const ctx=canvas.getContext('2d');
        stars[i].forEach(s=>drawStar(ctx,s.x*width,s.y*4003,s.r,s.blue?'#bfe8ff':'rgba(250,245,245,.45)'));
      });
    }
    paint();
    const resize=new ResizeObserver(paint);resize.observe(wrap);
    function onMove(e){
      if(width<992)return;
      const r=wrap.getBoundingClientRect();
      pointer={time:performance.now(),from:offsets.map(o=>({...o})),x:(e.clientX-r.left)/r.width-.5,y:(e.clientY-r.top)/4003-.5};
    }
    function animate(now){
      if(width>=992){
        canvases.current.forEach((c,i)=>{
          if(pointer){
            const t=Math.min(1,(now-pointer.time)/600),ease=1-(1-t)**2;
            offsets[i]={x:pointer.from[i].x+(pointer.x*(i+1)*6-pointer.from[i].x)*ease,y:pointer.from[i].y+(pointer.y*(i+1)*6-pointer.from[i].y)*ease};
          }else{
            const progress=((now-started)%40000)/20000;
            const drift=progress>1?2-progress:progress;
            offsets[i]={x:drift*(i+1)*2,y:drift*(i+1)};
          }
          c.style.transform=`translate3d(${offsets[i].x}px,${offsets[i].y}px,0)`;
        });
      }else canvases.current.forEach(c=>c.style.transform='none');
    }
    const stopLoop=visibilityLoop(wrap,animate);wrap.addEventListener('pointermove',onMove);
    return()=>{stopLoop();resize.disconnect();wrap.removeEventListener('pointermove',onMove)};
  },[]);
  return <div className="stars" aria-hidden="true">{[0,1,2].map(i=><canvas key={i} ref={e=>canvases.current[i]=e}/>)}</div>;
}
function Arrow({next,onClick,disabled}){
  return <button className={`arrow ${next?'next':''}`} aria-label={next?'Next slide':'Previous slide'} aria-disabled={disabled} tabIndex={disabled?-1:0} onClick={onClick}>
    <svg viewBox="0 0 32 32" fill="none" aria-hidden="true"><circle cx="16" cy="16" r="16" fill="currentColor"/><path d="M14 8C13.1667 10.1667 10.4 14.7 6 15.5M6 15.5C10.4 16.3 13.1667 20.8333 14 23M6 15.5H26" stroke="black" strokeWidth="1.5"/></svg>
  </button>;
}
export default function App(){
  const section=useRef(null),drag=useRef(null),track=useRef(null);
  const [active,setActive]=useState(0),[delta,setDelta]=useState(0),[dragging,setDragging]=useState(false);
  const [layout,setLayout]=useState({slide:457.515625,start:493.6484375,gap:95});
  useEffect(()=>{
    const measure=()=>{
      const w=section.current.clientWidth;
      const mobile=w<992,pad=mobile?(w<768?16:32):0;
      const inner=mobile?w-pad*2:w-64;
      const tw=inner*.95;
      const sw=mobile?Math.min(tw,w*(w<768?.85:.9)):(w<=1550&&w>=1025?tw*.35:Math.min(848,tw));
      setLayout({slide:sw,start:pad+(inner-tw)/2+(inner-sw)/2,gap:mobile?40:95});
    };
    measure();const ro=new ResizeObserver(measure);ro.observe(section.current);return()=>ro.disconnect();
  },[]);
  const go=i=>setActive(Math.max(0,Math.min(3,i)));
  function down(e){if(e.button!==0)return;drag.current={x:e.clientX,time:performance.now(),delta:0};setDragging(true);e.currentTarget.setPointerCapture(e.pointerId);}
  function move(e){if(!drag.current)return;let d=e.clientX-drag.current.x;if((active===0&&d>0)||(active===3&&d<0))d=Math.sign(d)*Math.pow(Math.abs(d),.85);drag.current.delta=d;setDelta(d);}
  function up(e){if(!drag.current)return;const {time,delta:currentDelta}=drag.current;const duration=performance.now()-time;const threshold=duration<300?Math.max(12,layout.slide*.05):Math.max(40,layout.slide*.18);if(Math.abs(currentDelta)>threshold)go(active+(currentDelta<0?1:-1));if(e?.pointerId!=null&&e.currentTarget.hasPointerCapture?.(e.pointerId))e.currentTarget.releasePointerCapture(e.pointerId);drag.current=null;setDelta(0);setDragging(false);}
  return <div><section id="features" className="meeting-capture" ref={section} aria-label="Four jobs, one app">
    <div className="blue-glow"/><Stars section={section}/>
    <div className={`carousel ${dragging?'dragging':''}`} onPointerDown={down} onPointerMove={move} onPointerUp={up} onPointerCancel={up}>
      <div className="slide-track" ref={track} style={{width:layout.slide, gap:layout.gap,transform:`translate3d(${layout.start-active*(layout.slide+layout.gap)+delta}px,0,0)`,transitionDuration:dragging?'0ms':'600ms'}}>
        {slides.map((s,i)=><article className="slide" key={s.image} style={{width:layout.slide}} role="group" aria-label={`${i+1} / 4`}>
          <p>{s.text}</p><div className="spacer"/><div className="android-frame"><img src={s.image} draggable="false" alt={['PingPimp Tweaks screen','PingPimp Merge screen','PingPimp Apps screen','PingPimp kernel tweaks screen'][i]}/></div>
        </article>)}
      </div>
    </div>
    <nav className="navigation" aria-label="PingPimp features carousel">
      <Arrow onClick={()=>go(active-1)} disabled={active===0}/>
      <div className="pagination">{slides.map((_,i)=><button key={i} aria-label={`Go to slide ${i+1}`} aria-current={active===i?'true':undefined} className={active===i?'active':''} onClick={()=>go(i)}/>)}</div>
      <Arrow next onClick={()=>go(active+1)} disabled={active===3}/>
    </nav>
  </section></div>;
}
