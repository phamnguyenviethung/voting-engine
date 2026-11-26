import {
  createContext,
  useCallback,
  useContext,
  useEffect,
  useRef,
  useState,
  type ReactNode,
} from 'react';
import {useLocation} from '@docusaurus/router';

export type LightboxItem =
  | {
      kind: 'image';
      src: string;
      alt?: string;
      aspectRatio?: number;
      isSvg?: boolean;
    }
  | {
      kind: 'svg';
      svgMarkup: string;
      aspectRatio: number;
      alt?: string;
    };

type LightboxState = {
  items: LightboxItem[];
  activeIndex: number;
};

type LightboxContextValue = {
  isOpen: boolean;
  items: LightboxItem[];
  activeIndex: number;
  openFromElement: (triggerEl: HTMLElement) => void;
  close: () => void;
  setActiveIndex: (index: number) => void;
};

const LightboxContext = createContext<LightboxContextValue | null>(null);

function findDiagramCaption(el: HTMLElement): string | undefined {
  const section = el.closest('section');
  if (section) {
    const title = section.querySelector('h1, h2, h3');
    const text = title?.textContent?.trim();
    if (text) return text;
  }
  const markdownRoot = el.closest('.markdown');
  if (markdownRoot) {
    const blocks = Array.from(markdownRoot.querySelectorAll('h1, h2, h3, [data-lightbox-item]'));
    const idx = blocks.indexOf(el);
    for (let i = idx - 1; i >= 0; i--) {
      const node = blocks[i];
      if (node && /^H[1-3]$/.test(node.tagName)) {
        const text = node.textContent?.replace(/#$/, '').trim();
        if (text) return text;
      }
    }
  }
  return undefined;
}

function serializeSvgForLightbox(svg: SVGSVGElement, container: HTMLElement): LightboxItem | null {
  const vb = svg.viewBox?.baseVal;
  let width = vb && vb.width > 0 ? vb.width : 0;
  let height = vb && vb.height > 0 ? vb.height : 0;

  if (!width || !height) {
    const rect = svg.getBoundingClientRect();
    width = rect.width;
    height = rect.height;
  }
  if (!width || !height) {
    return null;
  }

  const clone = svg.cloneNode(true) as SVGSVGElement;
  if (!clone.getAttribute('viewBox')) {
    clone.setAttribute('viewBox', `0 0 ${width} ${height}`);
  }
  clone.removeAttribute('width');
  clone.removeAttribute('height');
  clone.style.removeProperty('max-width');
  clone.style.removeProperty('min-width');
  clone.style.width = '100%';
  clone.style.height = '100%';
  clone.style.display = 'block';
  clone.setAttribute('preserveAspectRatio', 'xMidYMid meet');

  const originalId = clone.getAttribute('id');
  let svgMarkup = clone.outerHTML;
  if (originalId) {
    const escaped = originalId.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
    svgMarkup = svgMarkup.replace(new RegExp(`${escaped}(?!\\d)`, 'g'), `${originalId}-lightbox`);
  }

  const alt =
    svg.getAttribute('aria-label')?.trim() ||
    svg.querySelector('title')?.textContent?.trim() ||
    findDiagramCaption(container);

  return {
    kind: 'svg',
    svgMarkup,
    aspectRatio: width / height,
    alt,
  };
}

function extractLightboxItem(container: HTMLElement): LightboxItem | null {
  const kind = container.dataset.lightboxItem;
  if (kind === 'image') {
    const img = container.querySelector('img');
    if (!img) return null;
    const src = img.currentSrc || img.getAttribute('src');
    if (!src) return null;
    const isSvg = /\.svg(?:[?#]|$)/i.test(src) || src.startsWith('data:image/svg+xml');
    let aspectRatio: number | undefined;
    const style = window.getComputedStyle(img);
    const rect = img.getBoundingClientRect();
    const padX = parseFloat(style.paddingLeft) + parseFloat(style.paddingRight) + parseFloat(style.borderLeftWidth) + parseFloat(style.borderRightWidth);
    const padY = parseFloat(style.paddingTop) + parseFloat(style.paddingBottom) + parseFloat(style.borderTopWidth) + parseFloat(style.borderBottomWidth);
    const contentW = rect.width - (Number.isFinite(padX) ? padX : 0);
    const contentH = rect.height - (Number.isFinite(padY) ? padY : 0);
    if (
      img.naturalWidth > 0 &&
      img.naturalHeight > 0 &&
      (!isSvg || !(img.naturalWidth === 300 && img.naturalHeight === 150))
    ) {
      aspectRatio = img.naturalWidth / img.naturalHeight;
    } else if (contentW > 0 && contentH > 0) {
      aspectRatio = contentW / contentH;
    }
    return {
      kind: 'image',
      src,
      alt: img.alt?.trim() || undefined,
      aspectRatio,
      isSvg,
    };
  }
  if (kind === 'mermaid') {
    const svg = container.querySelector<SVGSVGElement>('.docusaurus-mermaid-container svg');
    if (!svg) return null;
    return serializeSvgForLightbox(svg, container);
  }
  return null;
}

export function LightboxProvider({children}: {children: ReactNode}): ReactNode {
  const [state, setState] = useState<LightboxState | null>(null);
  const lastFocusedRef = useRef<HTMLElement | null>(null);
  const {pathname} = useLocation();

  const close = useCallback(() => {
    setState(null);
    const previous = lastFocusedRef.current;
    lastFocusedRef.current = null;
    if (previous && previous.isConnected) {
      requestAnimationFrame(() => previous.focus());
    }
  }, []);

  useEffect(() => {
    setState(null);
    lastFocusedRef.current = null;
  }, [pathname]);

  const openFromElement = useCallback((triggerEl: HTMLElement) => {
    const candidates = Array.from(document.querySelectorAll<HTMLElement>('[data-lightbox-item]'));
    const items: LightboxItem[] = [];
    let activeIndex = -1;

    for (const node of candidates) {
      const extracted = extractLightboxItem(node);
      if (!extracted) continue;
      if (node === triggerEl) {
        activeIndex = items.length;
      }
      items.push(extracted);
    }

    if (activeIndex < 0) {
      const single = extractLightboxItem(triggerEl);
      if (!single) return;
      items.push(single);
      activeIndex = 0;
    }

    lastFocusedRef.current = document.activeElement instanceof HTMLElement ? document.activeElement : triggerEl;
    setState({items, activeIndex});
  }, []);

  const setActiveIndex = useCallback((index: number) => {
    setState((prev) => {
      if (!prev || prev.items.length === 0) return prev;
      const wrapped = ((index % prev.items.length) + prev.items.length) % prev.items.length;
      return {...prev, activeIndex: wrapped};
    });
  }, []);

  return (
    <LightboxContext.Provider
      value={{
        isOpen: state !== null,
        items: state?.items ?? [],
        activeIndex: state?.activeIndex ?? 0,
        openFromElement,
        close,
        setActiveIndex,
      }}>
      {children}
    </LightboxContext.Provider>
  );
}

export function useLightbox(): LightboxContextValue {
  const ctx = useContext(LightboxContext);
  if (!ctx) {
    throw new Error('useLightbox must be used inside LightboxProvider');
  }
  return ctx;
}
