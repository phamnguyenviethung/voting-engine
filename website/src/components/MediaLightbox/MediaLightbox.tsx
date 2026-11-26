import {
  useCallback,
  useEffect,
  useRef,
  useState,
  type CSSProperties,
  type MouseEvent as ReactMouseEvent,
  type PointerEvent as ReactPointerEvent,
  type ReactNode,
} from 'react';
import {useLightbox} from './MediaLightboxContext';
import styles from './MediaLightbox.module.css';

const MIN_SCALE = 1;
const MAX_SCALE = 5;
const BUTTON_ZOOM_FACTOR = 1.35;
const DOUBLE_CLICK_SCALE = 2.25;

type Point = {x: number; y: number};

function clampScale(value: number): number {
  return Math.min(MAX_SCALE, Math.max(MIN_SCALE, value));
}

function distanceBetween(a: Point, b: Point): number {
  return Math.hypot(a.x - b.x, a.y - b.y);
}

function midpointBetween(a: Point, b: Point): Point {
  return {x: (a.x + b.x) / 2, y: (a.y + b.y) / 2};
}

export function MediaLightbox(): ReactNode {
  const {isOpen, items, activeIndex, close, setActiveIndex} = useLightbox();

  const [scale, setScale] = useState(1);
  const [offset, setOffset] = useState<Point>({x: 0, y: 0});
  const [isDragging, setIsDragging] = useState(false);

  const stageRef = useRef<HTMLDivElement | null>(null);
  const closeBtnRef = useRef<HTMLButtonElement | null>(null);
  const pointersRef = useRef<Map<number, Point>>(new Map());
  const movedRef = useRef(0);
  const downOnContentRef = useRef(false);
  const pinchStartDistRef = useRef<number | null>(null);
  const pinchLastMidRef = useRef<Point | null>(null);
  const scaleRef = useRef(scale);
  const offsetRef = useRef(offset);

  scaleRef.current = scale;
  offsetRef.current = offset;

  const activeItem = items[activeIndex];
  const hasMultiple = items.length > 1;

  const resetTransform = useCallback(() => {
    setScale(1);
    setOffset({x: 0, y: 0});
  }, []);

  useEffect(() => {
    resetTransform();
  }, [isOpen, activeIndex, resetTransform]);

  useEffect(() => {
    if (!isOpen) return;
    const prevHtmlOverflow = document.documentElement.style.overflow;
    const prevBodyOverflow = document.body.style.overflow;
    document.documentElement.style.overflow = 'hidden';
    document.body.style.overflow = 'hidden';
    requestAnimationFrame(() => closeBtnRef.current?.focus());

    return () => {
      document.documentElement.style.overflow = prevHtmlOverflow;
      document.body.style.overflow = prevBodyOverflow;
    };
  }, [isOpen]);

  const zoomAtPoint = useCallback((nextScaleRaw: number, clientPoint?: Point) => {
    const s1 = scaleRef.current;
    const s2 = clampScale(nextScaleRaw);
    if (s2 <= 1.001) {
      setScale(1);
      setOffset({x: 0, y: 0});
      return;
    }

    const stage = stageRef.current;
    if (!stage || !clientPoint) {
      const ratio = s2 / s1;
      setScale(s2);
      setOffset((prev) => ({x: prev.x * ratio, y: prev.y * ratio}));
      return;
    }

    const rect = stage.getBoundingClientRect();
    const rel = {
      x: clientPoint.x - (rect.left + rect.width / 2),
      y: clientPoint.y - (rect.top + rect.height / 2),
    };
    const o1 = offsetRef.current;
    const ratio = s2 / s1;
    setScale(s2);
    setOffset({
      x: rel.x - (rel.x - o1.x) * ratio,
      y: rel.y - (rel.y - o1.y) * ratio,
    });
  }, []);

  useEffect(() => {
    if (!isOpen) return;
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key === 'Escape') {
        event.preventDefault();
        close();
      } else if (event.key === 'ArrowLeft' && hasMultiple) {
        event.preventDefault();
        setActiveIndex(activeIndex - 1);
      } else if (event.key === 'ArrowRight' && hasMultiple) {
        event.preventDefault();
        setActiveIndex(activeIndex + 1);
      } else if (event.key === '+' || event.key === '=') {
        event.preventDefault();
        zoomAtPoint(scaleRef.current * BUTTON_ZOOM_FACTOR);
      } else if (event.key === '-' || event.key === '_') {
        event.preventDefault();
        zoomAtPoint(scaleRef.current / BUTTON_ZOOM_FACTOR);
      } else if (event.key === '0') {
        event.preventDefault();
        resetTransform();
      }
    };
    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  }, [isOpen, activeIndex, hasMultiple, close, setActiveIndex, zoomAtPoint, resetTransform]);

  useEffect(() => {
    const stage = stageRef.current;
    if (!isOpen || !stage) return;
    const onWheel = (event: WheelEvent) => {
      event.preventDefault();
      const factor = Math.exp(-event.deltaY * 0.0025);
      zoomAtPoint(scaleRef.current * factor, {x: event.clientX, y: event.clientY});
    };
    stage.addEventListener('wheel', onWheel, {passive: false});
    return () => stage.removeEventListener('wheel', onWheel);
  }, [isOpen, zoomAtPoint]);

  const handlePointerDown = useCallback((event: ReactPointerEvent<HTMLDivElement>) => {
    if (event.button !== 0 && event.pointerType === 'mouse') return;
    const target = event.target as HTMLElement;
    if (target.closest('button')) return;

    pointersRef.current.set(event.pointerId, {x: event.clientX, y: event.clientY});
    movedRef.current = 0;
    downOnContentRef.current = Boolean(target.closest('[data-lightbox-content]'));

    if (pointersRef.current.size === 1) {
      setIsDragging(scaleRef.current > 1);
      pinchStartDistRef.current = null;
      pinchLastMidRef.current = null;
    } else if (pointersRef.current.size === 2) {
      const [a, b] = Array.from(pointersRef.current.values());
      if (a && b) {
        pinchStartDistRef.current = distanceBetween(a, b);
        pinchLastMidRef.current = midpointBetween(a, b);
      }
      setIsDragging(false);
    }
  }, []);

  const handlePointerMove = useCallback(
    (event: ReactPointerEvent<HTMLDivElement>) => {
      const prev = pointersRef.current.get(event.pointerId);
      if (!prev) return;

      const current: Point = {x: event.clientX, y: event.clientY};
      pointersRef.current.set(event.pointerId, current);

      if (
        (scaleRef.current > 1 || pointersRef.current.size >= 2) &&
        !event.currentTarget.hasPointerCapture(event.pointerId)
      ) {
        try {
          event.currentTarget.setPointerCapture(event.pointerId);
        } catch {
          // Ignore synthetic events without an active pointer.
        }
      }

      if (pointersRef.current.size === 1) {
        const dx = current.x - prev.x;
        const dy = current.y - prev.y;
        movedRef.current += Math.hypot(dx, dy);
        if (scaleRef.current > 1) {
          setOffset((o) => ({x: o.x + dx, y: o.y + dy}));
        }
        return;
      }

      if (pointersRef.current.size === 2) {
        const [a, b] = Array.from(pointersRef.current.values());
        if (!a || !b) return;
        const dist = distanceBetween(a, b);
        const mid = midpointBetween(a, b);
        const prevDist = pinchStartDistRef.current;
        const prevMid = pinchLastMidRef.current;
        if (prevDist && prevDist > 0 && prevMid) {
          const factor = dist / prevDist;
          const nextScale = clampScale(scaleRef.current * factor);
          const stage = stageRef.current;
          if (stage) {
            const rect = stage.getBoundingClientRect();
            const rel = {
              x: mid.x - (rect.left + rect.width / 2),
              y: mid.y - (rect.top + rect.height / 2),
            };
            const o1 = offsetRef.current;
            const ratio = nextScale / scaleRef.current;
            const dxMid = mid.x - prevMid.x;
            const dyMid = mid.y - prevMid.y;
            if (nextScale <= 1.001) {
              setScale(1);
              setOffset({x: 0, y: 0});
            } else {
              setScale(nextScale);
              setOffset({
                x: rel.x - (rel.x - (o1.x + dxMid)) * ratio,
                y: rel.y - (rel.y - (o1.y + dyMid)) * ratio,
              });
            }
          }
        }
        pinchStartDistRef.current = dist;
        pinchLastMidRef.current = mid;
        movedRef.current += 10;
      }
    },
    [],
  );

  const handlePointerEnd = useCallback((event: ReactPointerEvent<HTMLDivElement>) => {
    pointersRef.current.delete(event.pointerId);
    if (pointersRef.current.size < 2) {
      pinchStartDistRef.current = null;
      pinchLastMidRef.current = null;
    }
    if (pointersRef.current.size === 0) {
      setIsDragging(false);
    }
  }, []);

  const handleStageClick = useCallback(
    (event: ReactMouseEvent<HTMLDivElement>) => {
      if (movedRef.current > 6 || downOnContentRef.current) return;
      const target = event.target as HTMLElement;
      if (!target.closest('[data-lightbox-content]') && !target.closest('button')) {
        close();
      }
    },
    [close],
  );

  const handleContentDoubleClick = useCallback(
    (event: ReactMouseEvent<HTMLDivElement>) => {
      event.stopPropagation();
      if (scaleRef.current > 1.05) {
        resetTransform();
      } else {
        zoomAtPoint(DOUBLE_CLICK_SCALE, {x: event.clientX, y: event.clientY});
      }
    },
    [resetTransform, zoomAtPoint],
  );

  if (!isOpen || !activeItem) {
    return null;
  }

  const zoomPercent = `${Math.round(scale * 100)}%`;
  const cursor = scale > 1 ? (isDragging ? 'grabbing' : 'grab') : 'zoom-in';

  return (
    <div
      className={styles.overlay}
      role="dialog"
      aria-modal="true"
      aria-label={activeItem.alt || 'Xem chi tiết sơ đồ và hình ảnh'}>
      <div className={styles.topbar}>
        <span className={styles.counter}>
          {hasMultiple ? `${activeIndex + 1} / ${items.length}` : activeItem.kind === 'svg' ? 'Sơ đồ' : 'Hình ảnh'}
        </span>

        <div className={styles.controls} role="toolbar" aria-label="Điều khiển phóng to thu nhỏ">
          <button
            type="button"
            className={styles.controlBtn}
            aria-label="Thu nhỏ"
            title="Thu nhỏ (-)"
            disabled={scale <= MIN_SCALE}
            onClick={() => zoomAtPoint(scaleRef.current / BUTTON_ZOOM_FACTOR)}>
            −
          </button>
          <button
            type="button"
            className={styles.controlBtn}
            aria-label="Đặt lại kích thước vừa màn hình"
            title="Đặt lại (0)"
            onClick={resetTransform}>
            {zoomPercent}
          </button>
          <button
            type="button"
            className={styles.controlBtn}
            aria-label="Phóng to"
            title="Phóng to (+)"
            disabled={scale >= MAX_SCALE}
            onClick={() => zoomAtPoint(scaleRef.current * BUTTON_ZOOM_FACTOR)}>
            +
          </button>
          <button
            ref={closeBtnRef}
            type="button"
            className={styles.controlBtn}
            aria-label="Đóng"
            title="Đóng (Esc)"
            onClick={close}>
            <svg width="18" height="18" viewBox="0 0 24 24" aria-hidden="true">
              <path
                fill="none"
                stroke="currentColor"
                strokeWidth="2"
                strokeLinecap="round"
                d="M6 6l12 12M18 6L6 18"
              />
            </svg>
          </button>
        </div>
      </div>

      <div
        ref={stageRef}
        className={styles.stage}
        onPointerDown={handlePointerDown}
        onPointerMove={handlePointerMove}
        onPointerUp={handlePointerEnd}
        onPointerCancel={handlePointerEnd}
        onClick={handleStageClick}>
        {hasMultiple && (
          <button
            type="button"
            className={`${styles.navBtn} ${styles.navPrev}`}
            aria-label="Hình trước"
            title="Hình trước (←)"
            onClick={() => setActiveIndex(activeIndex - 1)}>
            <svg width="20" height="20" viewBox="0 0 24 24" aria-hidden="true">
              <path
                fill="none"
                stroke="currentColor"
                strokeWidth="2.2"
                strokeLinecap="round"
                strokeLinejoin="round"
                d="M15 6l-6 6 6 6"
              />
            </svg>
          </button>
        )}

        <div
          className={styles.transformLayer}
          style={{
            transform: `translate3d(${offset.x}px, ${offset.y}px, 0) scale(${scale})`,
            transition: isDragging ? 'none' : 'transform 120ms ease-out',
            cursor,
          }}
          onDoubleClick={handleContentDoubleClick}>
          {activeItem.kind === 'image' ? (
            <img
              data-lightbox-content=""
              src={activeItem.src}
              alt={activeItem.alt ?? ''}
              className={`${styles.image}${activeItem.isSvg ? ` ${styles.imageSvg}` : ''}`}
              style={
                activeItem.aspectRatio
                  ? ({'--img-ratio': String(activeItem.aspectRatio)} as CSSProperties)
                  : undefined
              }
              draggable={false}
            />
          ) : (
            <div
              data-lightbox-content=""
              className={styles.svgCard}
              style={{'--svg-ratio': String(activeItem.aspectRatio)} as CSSProperties}>
              <div
                className={styles.svgInner}
                // eslint-disable-next-line react/no-danger
                dangerouslySetInnerHTML={{__html: activeItem.svgMarkup}}
              />
            </div>
          )}
        </div>

        {hasMultiple && (
          <button
            type="button"
            className={`${styles.navBtn} ${styles.navNext}`}
            aria-label="Hình tiếp theo"
            title="Hình tiếp theo (→)"
            onClick={() => setActiveIndex(activeIndex + 1)}>
            <svg width="20" height="20" viewBox="0 0 24 24" aria-hidden="true">
              <path
                fill="none"
                stroke="currentColor"
                strokeWidth="2.2"
                strokeLinecap="round"
                strokeLinejoin="round"
                d="M9 6l6 6-6 6"
              />
            </svg>
          </button>
        )}
      </div>

      {activeItem.alt && (
        <div className={styles.footer}>
          <p className={styles.caption}>
            <span className={styles.captionText}>{activeItem.alt}</span>
          </p>
        </div>
      )}
    </div>
  );
}
