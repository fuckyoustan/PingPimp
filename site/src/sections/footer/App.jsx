const groups={
  Project:[['GitHub','https://github.com/fuckyoustan/PingPimp'],['Releases','https://github.com/fuckyoustan/PingPimp/releases'],['Issues','https://github.com/fuckyoustan/PingPimp/issues'],['MIT license','https://github.com/fuckyoustan/PingPimp/blob/main/LICENSE']],
  Community:[['Telegram channel','https://t.me/EverythingAboutArchive'],['Telegram group','https://t.me/EverythingAboutArchiveGroup']],
  App:[['Features','#features'],['Screenshots','#screens'],['Install','#install'],['FAQ','#faq']],
};
function LinkGroup({name}){return <nav className="footer-links" aria-label={name}><div className="footer-title">{name}</div>{groups[name].map(([label,href])=><a key={label} className="footer-link" href={href} target={href.startsWith('http')?'_blank':undefined} rel={href.startsWith('http')?'noopener noreferrer':undefined}>{label}</a>)}</nav>}
export default function App(){return <footer className="section-footer" id="community"><div className="footer-container">
  <div className="logo-row"><a href="#top" aria-label="PingPimp home"><img src="img/pingpimp-wordmark.svg" alt="PingPimp" width="143" height="29"/></a><p>Stop blaming lag.</p></div>
  <div className="footer-grid"><div className="company-column"><LinkGroup name="Project"/><LinkGroup name="Community"/></div><LinkGroup name="App"/><a className="try-button" href="https://github.com/fuckyoustan/PingPimp/releases"><span className="button-text">DOWNLOAD PINGPIMP</span><span className="button-gradient" aria-hidden="true"/></a></div>
  <div className="footer-bottom"><p>PingPimp changes core Linux networking settings. Switch tweaks off before removing the app so saved values can be restored. Use it at your own risk.</p><p className="copyright">PingPimp · MIT License · Android 8.0+</p></div>
</div></footer>}
