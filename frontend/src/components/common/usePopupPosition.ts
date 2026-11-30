import { useLayoutEffect, useState, type CSSProperties, type RefObject } from 'react';

const GAP = 6;
const MARGIN = 8;

/**
 * Where a popup rendered in <body> goes: fixed under its anchor (above it when there is no room below), aligned to the
 * anchor's start edge and kept on screen. Fixed, so a scrolling dialog or a table cell does not clip it.
 */
export function usePopupPosition(anchor: RefObject<HTMLElement>, popup: RefObject<HTMLElement>, dir: 'ltr' | 'rtl') {
  const [style, setStyle] = useState<CSSProperties>({ visibility: 'hidden' });

  useLayoutEffect(() => {
    const place = () => {
      const field = anchor.current?.getBoundingClientRect();
      const box = popup.current?.getBoundingClientRect();
      if (!field || !box) return;
      const below = window.innerHeight - field.bottom - GAP - MARGIN >= box.height;
      const top = below ? field.bottom + GAP : Math.max(MARGIN, field.top - GAP - box.height);
      const start = dir === 'rtl' ? field.right - box.width : field.left;
      const left = Math.min(Math.max(MARGIN, start), window.innerWidth - box.width - MARGIN);
      setStyle({ top, left });
    };
    place();
    const observer = new ResizeObserver(place);
    if (popup.current) observer.observe(popup.current);
    window.addEventListener('resize', place);
    window.addEventListener('scroll', place, true);
    return () => {
      observer.disconnect();
      window.removeEventListener('resize', place);
      window.removeEventListener('scroll', place, true);
    };
  }, [anchor, popup, dir]);
  return style;
}
