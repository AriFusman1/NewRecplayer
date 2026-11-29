import { useEffect, useRef, useState } from 'react';
import { NavLink, useLocation, useNavigate } from 'react-router-dom';
import { useI18n, type MessageKey } from '../../i18n';
import { useUpload } from '../../state/upload';
import { Icon } from '../common/Icon';
import { Popover } from '../common/Popover';
import { PLAYING_PATH } from '../playback/NowPlaying';

interface Page {
  to: string;
  icon: string;
  label: MessageKey;
}

interface Menu {
  icon: string;
  label: MessageKey;
  pages: Page[];
}

const UPLOAD = '/upload';

/** What the bar shows: the pages used all the time, then two menus for the rest (they open upward). */
const ITEMS: (Page | Menu)[] = [
  { to: '/', icon: 'player', label: 'nav.player' },
  { to: PLAYING_PATH, icon: 'layers', label: 'nav.playing' },
  { to: '/events', icon: 'bolt', label: 'nav.events' },
  {
    icon: 'upload', label: 'nav.data', pages: [
      { to: UPLOAD, icon: 'upload', label: 'nav.upload' },
      { to: '/autotag', icon: 'filter', label: 'nav.autotag' },
      { to: '/history', icon: 'history', label: 'nav.history' },
    ],
  },
  {
    icon: 'edit', label: 'nav.settings', pages: [
      { to: '/icds', icon: 'file', label: 'nav.icds' },
      { to: '/catalog', icon: 'tag', label: 'nav.catalog' },
    ],
  },
];

/** True when the current path is the page or below it ("/" only matches itself). */
export function onPage(pathname: string, to: string): boolean {
  return to === '/' ? pathname === '/' : pathname === to || pathname.startsWith(`${to}/`);
}

export function BottomNav() {
  const { t } = useI18n();
  const { busy } = useUpload();
  return (
    <nav className="bottom-nav">
      {ITEMS.map((item) => ('to' in item ? (
        <NavLink key={item.to} to={item.to} end={item.to === '/'} className={({ isActive }) => (isActive ? 'active' : '')}>
          <span className="nav-icon"><Icon name={item.icon} size={19} /></span>
          <span>{t(item.label)}</span>
        </NavLink>
      ) : (
        <NavMenu key={item.label} menu={item} uploadBusy={busy} />
      )))}
    </nav>
  );
}

/** A bar button that opens its pages above it; it looks active while one of its pages is shown. */
function NavMenu({ menu, uploadBusy }: { menu: Menu; uploadBusy: boolean }) {
  const { t } = useI18n();
  const { pathname } = useLocation();
  const navigate = useNavigate();
  const button = useRef<HTMLButtonElement>(null);
  const [open, setOpen] = useState(false);
  const current = menu.pages.find((page) => onPage(pathname, page.to));
  const showDot = uploadBusy && menu.pages.some((page) => page.to === UPLOAD);

  useEffect(() => setOpen(false), [pathname]);

  return (
    <>
      <button ref={button} type="button" className={`nav-menu${current ? ' active' : ''}`} aria-haspopup="menu" aria-expanded={open}
        onClick={() => setOpen(!open)}>
        <span className="nav-icon">
          <Icon name={current?.icon ?? menu.icon} size={19} />
          {showDot && <span className="nav-dot" title={t('upload.inProgress')} />}
        </span>
        <span>{current ? `${t(menu.label)}: ${t(current.label)}` : t(menu.label)}</span>
      </button>
      {open && (
        <Popover anchor={button.current} onClose={() => setOpen(false)} className="nav-popup" above>
          <div role="menu" className="col">
            {menu.pages.map((page) => (
              <button key={page.to} type="button" role="menuitem" className={`nav-popup-item${current === page ? ' active' : ''}`}
                onClick={() => navigate(page.to)}>
                <Icon name={page.icon} size={16} />
                <span className="grow">{t(page.label)}</span>
                {page.to === UPLOAD && uploadBusy && <span className="nav-dot inline" title={t('upload.inProgress')} />}
              </button>
            ))}
          </div>
        </Popover>
      )}
    </>
  );
}
