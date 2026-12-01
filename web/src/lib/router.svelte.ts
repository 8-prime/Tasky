/** A tiny history-API router: the server answers every app path with index.html. */
class Router {
  path = $state(location.pathname);
  query = $state(new URLSearchParams(location.search));

  constructor() {
    window.addEventListener('popstate', () => this.sync());
  }

  private sync() {
    this.path = location.pathname;
    this.query = new URLSearchParams(location.search);
  }

  /** [keepScroll] for changes within the same page, like filters kept in the query. */
  navigate(to: string, opts: { replace?: boolean; keepScroll?: boolean } = {}) {
    if (to === location.pathname + location.search) return;
    if (opts.replace) history.replaceState(null, '', to);
    else history.pushState(null, '', to);
    this.sync();
    if (!opts.keepScroll) window.scrollTo(0, 0);
  }

  /** Path segments: `/lists/abc` → `['lists', 'abc']`. */
  get segments(): string[] {
    return this.path.split('/').filter(Boolean);
  }
}

export const router = new Router();

/** Click handler for `<a href>` links: navigate in-app unless a modifier asks for a new tab. */
export function link(e: MouseEvent) {
  const a = e.currentTarget as HTMLAnchorElement;
  if (e.defaultPrevented || e.button !== 0 || e.metaKey || e.ctrlKey || e.shiftKey || e.altKey) return;
  e.preventDefault();
  router.navigate(a.pathname + a.search);
}
