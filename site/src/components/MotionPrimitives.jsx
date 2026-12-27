import { useEffect, useRef } from 'react';
import { motion, stagger, useAnimate, useInView, useReducedMotion } from 'framer-motion';

export const ease = [0.2, 0, 0, 1];
export const spring = { type: 'spring', stiffness: 300, damping: 28 };

export function Reveal({ children, className, as = 'div', ...props }) {
  const ref = useRef(null);
  const visible = useInView(ref, { once: true, amount: 0.12 });
  const reduced = useReducedMotion();
  const Element = motion[as] || motion.div;
  return <Element {...props} className={className} ref={ref} data-motion-reveal initial={false} animate={reduced || visible ? 'visible' : 'hidden'}
    variants={{ hidden: { opacity: 0, y: 24 }, visible: { opacity: 1, y: 0 } }}
    transition={{ duration: reduced ? 0 : 0.55, ease }}>{children}</Element>;
}

export function Stagger({ children, ...props }) {
  const [scope, animate] = useAnimate();
  const visible = useInView(scope, { once: true, amount: 0.12 });
  const reduced = useReducedMotion();
  useEffect(() => {
    const items = scope.current.querySelectorAll('[data-stagger-item]');
    if (!items.length) return;
    const animation = animate(items, { opacity: visible || reduced ? 1 : 0, y: visible || reduced ? 0 : 20 },
      { duration: visible && !reduced ? 0.5 : 0, delay: visible && !reduced ? stagger(0.07) : 0, ease });
    return () => animation.stop();
  }, [visible, reduced, animate, scope]);
  return <div {...props} ref={scope} data-motion-stagger>{children}</div>;
}

function useInteraction(className = '') {
  const reduced = useReducedMotion();
  const radius = className.includes('btn') ? 20 : 14;
  return { initial: false, whileHover: reduced ? {} : { y: -2, scale: 1.025, borderRadius: radius },
    whileTap: reduced ? {} : { y: 0, scale: 0.96, borderRadius: 12 }, transition: spring };
}

export function MotionLink({ children, className, class: astroClass, ...props }) {
  const classes = [className, astroClass].filter(Boolean).join(' ');
  return <motion.a {...props} className={classes} {...useInteraction(classes)}>{children}</motion.a>;
}

export function MotionButton({ children, className, class: astroClass, ...props }) {
  const classes = [className, astroClass].filter(Boolean).join(' ');
  return <motion.button type="button" {...props} className={classes} {...useInteraction(classes)}>{children}</motion.button>;
}
