import {useEffect, useLayoutEffect, useRef} from 'react';
import gsap from 'gsap';
import {ScrollTrigger} from 'gsap/ScrollTrigger';
import {observeVisibility} from '../../lib/ambient.js';

gsap.registerPlugin(ScrollTrigger);

// The content and palette stay separate from the animation so the section is easy to edit.
const statistics = [
  {tone: 'orange', title: 'Android 8.0+', description: 'Minimum Android version: API 26'},
  {tone: 'pink', title: 'Kotlin + Rust', description: 'Compose UI and a Rust merge engine'},
  {tone: 'blue', title: 'MIT', description: 'Free and open source'},
];

function PointerGrid({sectionRef}) {
  const canvasRef = useRef(null);
  useEffect(() => {
    const section = sectionRef.current;
    const canvas = canvasRef.current;
    const context = canvas.getContext('2d');
    const cells = new Map();
    let width, height, gradient, frame = 0, active = false, lastCell = '', point = null, visible = true, idleTimer;
    const resize = () => {
      width = section.clientWidth;
      height = section.clientHeight;
      const scale = Math.min(devicePixelRatio || 1, 2);
      canvas.width = width * scale;
      canvas.height = height * scale;
      canvas.style.width = `${width}px`;
      canvas.style.height = `${height}px`;
      context.setTransform(scale, 0, 0, scale, 0, 0);
      gradient = context.createLinearGradient(0, 0, width, 0);
      [[0,'#ffa8bb'],[.33,'#f55200'],[.66,'#9600ff'],[1,'#fff58c']].forEach(([stop,color]) => gradient.addColorStop(stop,color));
    };
    const observer = new ResizeObserver(resize);
    observer.observe(section);
    const move = event => {
      const bounds = section.getBoundingClientRect();
      point = {x:event.clientX-bounds.left,y:event.clientY-bounds.top};
      active = true;
      clearTimeout(idleTimer);
      idleTimer = setTimeout(() => {active = false;}, 180);
      start();
    };
    const leave = () => {active = false; clearTimeout(idleTimer);};
    section.addEventListener('mousemove',move);
    section.addEventListener('mouseleave',leave);
    const draw = () => {
      frame = 0;
      context.clearRect(0,0,width,height);
      if (active && point && width >= 992) {
        const column = Math.floor(point.x/80), row = Math.floor(point.y/80);
        const key = `${column}:${row}`;
        if (lastCell !== key) {
          lastCell = key;
          for(let y=-1;y<=1;y++) for(let x=-1;x<=1;x++) {
            const col=column+x, r=row+y;
            if(col<0 || r<0 || col*80>=width || r*80>=height) continue;
            if((x===0 && y===0) || Math.random()<.9) cells.set(`${col}:${r}`,{x:col*80,y:r*80,life:120});
          }
        }
      }
      context.strokeStyle = gradient;
      context.lineWidth = 1;
      cells.forEach((cell,key) => {
        cell.life -= 1;
        if(cell.life<=0) {cells.delete(key);return;}
        context.globalAlpha=cell.life/255*.6;
        context.strokeRect(cell.x,cell.y,80,80);
      });
      context.globalAlpha=1;
      if (visible && (active || cells.size > 0)) frame = requestAnimationFrame(draw);
    };
    const start = () => {
      if (visible && !frame && (active || cells.size > 0)) frame = requestAnimationFrame(draw);
    };
    const disconnect = observeVisibility(section, value => {
      visible = value;
      if (value) {
        draw();
        start();
      } else if (frame) {
        cancelAnimationFrame(frame);
        frame = 0;
      }
    });
    resize();
    return () => {if (frame) cancelAnimationFrame(frame);clearTimeout(idleTimer);disconnect();observer.disconnect();section.removeEventListener('mousemove',move);section.removeEventListener('mouseleave',leave);};
  },[sectionRef]);
  return <canvas className="pointer-grid" ref={canvasRef} aria-hidden="true"/>;
}

export default function App() {
  const section = useRef(null);
  const trigger = useRef(null);
  useLayoutEffect(() => {
    const media = gsap.matchMedia();
    let disposed = false;
    document.fonts.ready.then(() => {
      if(disposed) return;
      media.add('(min-width: 992px)',() => {
        const cards = [...section.current.querySelectorAll('.stat-column')];
        const circles = cards.map(card => card.querySelector('.stat-circle'));
        const trails = cards.map(card => card.querySelector('.stat-trail'));
        const distances = () => circles.map(circle => trigger.current.getBoundingClientRect().bottom-circle.getBoundingClientRect().bottom);
        const offsets = distances();
        cards.forEach((card,i) => {
          gsap.set(card,{opacity:0});
          gsap.set(circles[i],{y:offsets[i],opacity:0});
          gsap.set(trails[i],{scaleY:0,opacity:0,transformOrigin:'center bottom'});
        });
        const sequence = gsap.timeline({defaults:{ease:'power3.out'},scrollTrigger:{trigger:trigger.current,start:'top top',end:'+=200%',scrub:1,pin:true,anticipatePin:1,invalidateOnRefresh:true}});
        cards.forEach((card,i) => {
          const start = i*.27;
          sequence.to(card,{opacity:1,duration:.001},start)
            .to(trails[i],{scaleY:1,opacity:.3,duration:.9},start)
            .to(circles[i],{y:0,opacity:1,duration:.9},start);
        });
      });
      ScrollTrigger.refresh();
    });
    return () => {disposed=true;media.revert();};
  },[]);
  return <div>
    <section className="teams-section" ref={section} aria-labelledby="teams-title">
      <PointerGrid sectionRef={section}/>
      <div className="section-container">
        <div className="scroll-stage" ref={trigger}>
          <div className="stage-content">
            <h2 id="teams-title">Built for Android.<br/><span>Open source.</span></h2>
            <div className="statistics">
              {statistics.map(stat => <div className={`stat-column ${stat.tone}`} key={stat.tone}>
                <div className="stat-circle"><div className="stat-copy"><p className="stat-title">{stat.title}</p><p className="stat-description">{stat.description}</p></div></div>
                <div className="stat-trail"/>
              </div>)}
            </div>
          </div>
        </div>
      </div>
    </section>
  </div>;
}
