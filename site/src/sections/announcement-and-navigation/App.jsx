import {useState,useEffect} from 'react';

const links=[['Features','#features'],['Install','#install'],['Screens','#screens'],['FAQ','#faq'],['Community','#community']];
const releases='https://github.com/fuckyoustan/PingPimp/releases';

export default function App(){
  const [mobileMenu,setMobileMenu]=useState(false);
  useEffect(()=>{const resize=()=>setMobileMenu(false);window.addEventListener('resize',resize);return()=>window.removeEventListener('resize',resize)},[]);
  return <header id="reconstruction" style={{'--menu-top':'94px'}}>
    <nav aria-label="Main navigation"><div className="nav-bar"><a className="brand" href="#top" aria-label="PingPimp home"><img src="img/pingpimp-wordmark.svg" alt="PingPimp"/></a>
      <div className={'nav-menu '+(mobileMenu?'menu-open':'')}><div className="nav-list">{links.map(([label,href])=><a key={label} href={href} onClick={()=>setMobileMenu(false)}>{label}</a>)}</div><div className="actions"><a className="signup" href={releases}>Download</a></div><div className="mobile-footer"><a className="signup" href={releases}>Download latest release</a></div></div>
      <div className="mobile-actions"><a className="signup" href={releases}>Download</a><button className={'hamburger '+(mobileMenu?'is-open':'')} aria-label={mobileMenu?'Close menu':'Open menu'} aria-expanded={mobileMenu} onClick={()=>setMobileMenu(!mobileMenu)}><span/><span/></button></div>
    </div></nav>
  </header>;
}
