import { useEffect, useRef, useState } from 'react';
import { motion, useReducedMotion, useScroll, useSpring, useTransform, useMotionValue } from 'framer-motion';

const fanVariants = {
  hidden: {},
  visible: { transition: { staggerChildren: 0.12, delayChildren: 0.18 } },
};

const phoneVariants = {
  hidden: { opacity: 0, '--ey': '66px', '--ez': '-170px', '--er': '6deg' },
  visible: { opacity: 1, '--ey': '0px', '--ez': '0px', '--er': '0deg', boxShadow: 'inset 0 0 0 1px color-mix(in srgb,var(--text) 10%,transparent),0 6px 18px color-mix(in srgb,var(--text) 10%,transparent),0 34px 80px -24px color-mix(in srgb,var(--text) 32%,transparent)', transition: { type: 'spring', stiffness: 190, damping: 24 } },
  popped: { '--pk': 1.2, '--pz': '140px', '--prx': '-7deg', boxShadow: 'inset 0 0 0 1px color-mix(in srgb,var(--accent) 52%,transparent),0 16px 36px color-mix(in srgb,var(--text) 15%,transparent),0 64px 150px -32px color-mix(in srgb,var(--text) 45%,transparent),0 0 96px -12px color-mix(in srgb,var(--accent) 38%,transparent)', transition: { type: 'spring', stiffness: 210, damping: 19 } },
  settled: { '--pk': 1, '--pz': '0px', '--prx': '0deg', transition: { type: 'spring', stiffness: 260, damping: 26 } },
};

function HeroPhone({ phone, index, popped, onToggle, reduced }) {
  const ref = useRef(null);
  const { scrollY } = useScroll();
  const parallax = useTransform(scrollY, [0, 1500], [0, -phone.speed * 3 * 1500]);
  const smoothY = useSpring(parallax, { stiffness: 100, damping: 30, mass: 0.5 });
  const pointerX = useSpring(useMotionValue(0), { stiffness: 180, damping: 22 });
  const pointerY = useSpring(useMotionValue(0), { stiffness: 180, damping: 22 });
  const rotateY = useTransform(pointerX, [-0.5, 0.5], [-10, 10]);
  const rotateX = useTransform(pointerY, [-0.5, 0.5], [8, -8]);

  return (
    <motion.button
      ref={ref}
      className={`${phone.cls}${popped ? ' pop' : ''}`}
      type="button"
      style={{ '--i': index, ...(reduced ? {} : { '--py': smoothY, '--ry': rotateY, '--rx': rotateX }) }}
      aria-pressed={popped}
      aria-label={`${phone.label} screenshot, pop out`}
      initial={reduced ? false : 'hidden'}
      animate={reduced ? undefined : popped ? 'popped' : 'visible'}
      variants={phoneVariants}
      whileHover={reduced ? undefined : { boxShadow: 'inset 0 0 0 1px color-mix(in srgb,var(--text) 12%,transparent),0 10px 26px color-mix(in srgb,var(--text) 13%,transparent),0 40px 96px -26px color-mix(in srgb,var(--text) 36%,transparent)', transition: { duration: 0.2 } }}
      onPointerMove={event => {
        if (reduced || event.pointerType !== 'mouse') return;
        const rect = event.currentTarget.getBoundingClientRect();
        pointerX.set((event.clientX - rect.left) / rect.width - 0.5);
        pointerY.set((event.clientY - rect.top) / rect.height - 0.5);
      }}
      onPointerLeave={() => { pointerX.set(0); pointerY.set(0); }}
      onClick={onToggle}
    >
      <img src={phone.file} width="720" height="1589" alt={phone.alt} {...(phone.fetch ? { fetchPriority: phone.fetch } : {})} />
    </motion.button>
  );
}

export default function HeroMotion({ phones }) {
  const [popped, setPopped] = useState(-1);
  const fan = useRef(null);
  const reduced = useReducedMotion();

  useEffect(() => {
    const fitFan = () => {
      const node = fan.current;
      if (!node) return;
      const frame = node.getBoundingClientRect();
      if (frame.width < 2) return;
      const current = parseFloat(node.style.getPropertyValue('--fs')) || 1;
      const phones = [...node.querySelectorAll('.ph')].map(phone => phone.getBoundingClientRect());
      const min = Math.min(...phones.map(rect => rect.left));
      const max = Math.max(...phones.map(rect => rect.right));
      const center = (frame.left + frame.right) / 2;
      const allowed = Math.min(window.innerWidth - 8 - center, center - 8);
      const half = Math.max(1, (max - min) / 2 / current);
      node.style.setProperty('--fs', Math.min(1, allowed / half).toFixed(4));
    };
    fitFan();
    window.addEventListener('resize', fitFan, { passive: true });
    window.addEventListener('load', fitFan);
    const observer = 'ResizeObserver' in window ? new ResizeObserver(fitFan) : null;
    if (observer) observer.observe(fan.current.closest('#hero'));
    return () => {
      window.removeEventListener('resize', fitFan);
      window.removeEventListener('load', fitFan);
      observer?.disconnect();
    };
  }, []);

  useEffect(() => {
    const settleOutside = event => {
      if (!event.target.closest?.('.fan')) setPopped(-1);
    };
    const settleEscape = event => {
      if (event.key === 'Escape') setPopped(-1);
    };
    document.addEventListener('pointerdown', settleOutside);
    document.addEventListener('keydown', settleEscape);
    return () => {
      document.removeEventListener('pointerdown', settleOutside);
      document.removeEventListener('keydown', settleEscape);
    };
  }, []);

  return (
    <motion.div ref={fan} className="fan" variants={fanVariants} initial={reduced ? false : 'hidden'} animate="visible">
      {phones.map((phone, index) => (
        <HeroPhone
          key={phone.file}
          phone={phone}
          index={index}
          popped={popped === index}
          onToggle={() => setPopped(current => current === index ? -1 : index)}
          reduced={reduced}
        />
      ))}
    </motion.div>
  );
}
