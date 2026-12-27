import { useState } from 'react';
import { motion, useReducedMotion } from 'framer-motion';
import { ease } from './MotionPrimitives';

function FaqItem({ item, index }) {
  const [open, setOpen] = useState(false);
  const [closing, setClosing] = useState(false);
  const reduced = useReducedMotion();
  const expanded = open || closing;
  const panelId = `faq-answer-${index}`;

  function toggle(event) {
    event.preventDefault();
    if (closing) {
      setClosing(false);
      setOpen(true);
    } else if (open) {
      setOpen(false);
      setClosing(true);
    } else {
      setOpen(true);
    }
  }

  return (
    <motion.details animate={{ borderRadius: expanded ? 32 : 24 }} transition={{ duration: reduced ? 0 : 0.35, ease }} open={expanded}>
      <summary aria-controls={panelId} onClick={toggle}>
        {item.q}
        <motion.span className="ms" aria-hidden="true" animate={{ rotate: expanded ? 180 : 0 }} transition={{ duration: reduced ? 0 : 0.35, ease }}>expand_more</motion.span>
      </summary>
      <motion.div id={panelId} className="faq-answer" data-faq-answer="true" initial={false}
        animate={open ? { height: 'auto', opacity: 1 } : { height: 0, opacity: 0 }}
        transition={{ duration: reduced ? 0 : 0.28, ease }}
        onAnimationComplete={() => { if (closing) setClosing(false); }}>
        <p dangerouslySetInnerHTML={{ __html: item.a }} />
      </motion.div>
    </motion.details>
  );
}

export default function FaqMotion({ faqs }) {
  return <div className="faq">{faqs.map((item, index) => <FaqItem key={item.q} item={item} index={index} />)}</div>;
}
