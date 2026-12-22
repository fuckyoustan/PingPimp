import {useEffect,useRef,useState} from 'react';

const caption='Win the match, then tell us.';
function ScrambleCaption(){
  const element=useRef(null);
  const [words,setWords]=useState(caption.split(' '));
  useEffect(()=>{
    let timer;let played=false;
    const observer=new IntersectionObserver(([entry])=>{
      if(!entry.isIntersecting||played)return;
      played=true;
      const start=performance.now();let last=0;
      timer=setInterval(()=>{
        const elapsed=performance.now()-start;
        if(elapsed>=1060){setWords(caption.split(' '));clearInterval(timer);return;}
        if(elapsed-last<65)return;last=elapsed;
        setWords(caption.split(' ').map((word,index)=>{
          const progress=Math.max(0,Math.min(1,(elapsed-index*15)/1000));
          const settled=Math.ceil(word.length*progress);
          return word.slice(0,settled)+Array.from({length:word.length-settled},()=>String.fromCharCode(65+Math.floor(Math.random()*26))).join('');
        }));
      },25);
    });
    observer.observe(element.current);
    return()=>{observer.disconnect();clearInterval(timer);};
  },[]);
  return <p ref={element} aria-label={caption} className="caption"><span aria-hidden="true">{words.map((word,i)=><span className="word" key={i}>{word}{i<words.length-1?' ':''}</span>)}</span></p>;
}

export default function App(){
 return <div><section className="start-section" aria-labelledby="start-title">
   <img className="rings" src="img/rings.png" alt="" />
   <div className="section-padding"><div className="content">
     <div className="eyebrow"><svg aria-hidden="true" viewBox="0 0 11 11"><path d="M5.45455.6313a.45455.45455 0 0 0-.9091 0A4.091 4.091 0 0 1 .45455 4.7222a.45455.45455 0 0 0 0 .9091 4.091 4.091 0 0 1 4.0909 4.0909.45455.45455 0 0 0 .9091 0 4.091 4.091 0 0 1 4.0909-4.0909.45455.45455 0 0 0 0-.9091A4.091 4.091 0 0 1 5.45455.6313Z" fill="currentColor"/></svg><ScrambleCaption/></div>
     <h1 id="start-title">Stop blaming lag.<br/><span>Take control with PingPimp.</span></h1>
     <p>Questions, bug reports, or hanging out with fellow flashaholics. If PingPimp helped, a star on GitHub is appreciated.</p>
     <a className="start-button" href="https://github.com/fuckyoustan/PingPimp/releases"><span className="button-text">Download latest release</span><span className="button-gradient" aria-hidden="true"/></a>
   </div></div>
 </section></div>;
}
