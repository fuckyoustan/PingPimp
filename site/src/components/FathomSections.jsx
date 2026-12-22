import AnnouncementAndNavigation from '../sections/announcement-and-navigation/App.jsx';
import '../sections/announcement-and-navigation/style.css';
import AiNotetakingHero from '../sections/ai-notetaking-hero/App.jsx';
import '../sections/ai-notetaking-hero/style.css';
import MeetingCaptureAnd from '../sections/meeting-capture-and/App.jsx';
import '../sections/meeting-capture-and/style.css';
import MoveWorkForwardFaster from '../sections/move-work-forward-faster/App.jsx';
import '../sections/move-work-forward-faster/style.css';
import FathomForTeamsAnd from '../sections/fathom-for-teams-and/App.jsx';
import '../sections/fathom-for-teams-and/style.css';
import ClarityMomentumAndEase from '../sections/clarity-momentum-and-ease/App.jsx';
import '../sections/clarity-momentum-and-ease/style.css';
import FathomTeamsWorkSmarter from '../sections/fathom-teams-work-smarter/App.jsx';
import '../sections/fathom-teams-work-smarter/style.css';
import MakeYourTeamUnstoppable from '../sections/make-your-team-unstoppable/App.jsx';
import '../sections/make-your-team-unstoppable/style.css';
import WorksWhereYouMeet from '../sections/works-where-you-meet/App.jsx';
import '../sections/works-where-you-meet/style.css';
import EveryTeamInFlow from '../sections/every-team-in-flow/App.jsx';
import '../sections/every-team-in-flow/style.css';
import StartTodayForFree from '../sections/start-today-for-free/App.jsx';
import '../sections/start-today-for-free/style.css';
import Footer from '../sections/footer/App.jsx';
import '../sections/footer/style.css';
import '../styles/fathom-section-reset.css';

export default function FathomSections() {
  return <>
    <div className="announcement-and-navigation-root" style={{ isolation: 'isolate', position: 'relative', zIndex: 100 }}><AnnouncementAndNavigation /></div>
    <div className="ai-notetaking-hero-root" style={{ isolation: 'isolate' }}><AiNotetakingHero /></div>
    <div className="meeting-capture-and-root" style={{ isolation: 'isolate' }}><MeetingCaptureAnd /></div>
    <div className="move-work-forward-faster-root" style={{ isolation: 'isolate' }}><MoveWorkForwardFaster /></div>
    <div className="fathom-for-teams-and-root" style={{ isolation: 'isolate' }}><FathomForTeamsAnd /></div>
    <div className="clarity-momentum-and-ease-root" style={{ isolation: 'isolate' }}><ClarityMomentumAndEase /></div>
    <div className="fathom-teams-work-smarter-root" style={{ isolation: 'isolate' }}><FathomTeamsWorkSmarter /></div>
    <div className="make-your-team-unstoppable-root" style={{ isolation: 'isolate' }}><MakeYourTeamUnstoppable /></div>
    <div className="works-where-you-meet-root" style={{ isolation: 'isolate' }}><WorksWhereYouMeet /></div>
    <div className="every-team-in-flow-root" style={{ isolation: 'isolate' }}><EveryTeamInFlow /></div>
    <div className="start-today-for-free-root" style={{ isolation: 'isolate' }}><StartTodayForFree /></div>
    <div className="footer-root" style={{ isolation: 'isolate' }}><Footer /></div>
  </>;
}
