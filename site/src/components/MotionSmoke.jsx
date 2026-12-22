import { useEffect, useState } from 'react';
import { motion } from 'framer-motion';

export default function MotionSmoke() {
  const [hydrated, setHydrated] = useState(false);

  useEffect(() => setHydrated(true), []);

  return (
    <motion.span
      aria-hidden="true"
      data-motion-smoke={hydrated ? 'hydrated' : 'server-rendered'}
      initial={{ opacity: 0 }}
      animate={{ opacity: 1 }}
      transition={{ duration: 0.12 }}
      style={{ position: 'absolute', width: 0, height: 0, overflow: 'hidden' }}
    />
  );
}
