import {useCallback, useRef, type MouseEvent, type ReactNode} from 'react';
import clsx from 'clsx';
import {useLightbox} from './MediaLightboxContext';
import styles from './LightboxFrame.module.css';

type LightboxFrameProps = {
  kind: 'image' | 'mermaid';
  label: string;
  children: ReactNode;
  className?: string;
};

/** Wraps an image or Mermaid diagram so clicking the media or corner button opens the lightbox. */
export function LightboxFrame({kind, label, children, className}: LightboxFrameProps): ReactNode {
  const frameRef = useRef<HTMLElement | null>(null);
  const {openFromElement} = useLightbox();

  const open = useCallback(() => {
    if (frameRef.current) {
      openFromElement(frameRef.current);
    }
  }, [openFromElement]);

  const handleContainerClick = useCallback(
    (event: MouseEvent<HTMLElement>) => {
      const target = event.target as HTMLElement;
      if (target.closest('a, button')) return;
      if (kind === 'image' && target.tagName !== 'IMG') return;
      open();
    },
    [kind, open],
  );

  const sharedProps = {
    'data-lightbox-item': kind,
    onClick: handleContainerClick,
  };

  const button = (
    <button
      type="button"
      className={styles.zoomButton}
      aria-label={label}
      title={label}
      onClick={(event) => {
        event.stopPropagation();
        open();
      }}>
      <svg width="16" height="16" viewBox="0 0 24 24" aria-hidden="true">
        <path
          fill="none"
          stroke="currentColor"
          strokeWidth="2"
          strokeLinecap="round"
          strokeLinejoin="round"
          d="M15 3h6v6M9 21H3v-6M21 3l-7 7M3 21l7-7"
        />
      </svg>
    </button>
  );

  // Image triggers can sit inside MDX <p> tags, where only phrasing elements (<span>) are valid HTML.
  if (kind === 'image') {
    return (
      <span
        ref={(node) => {
          frameRef.current = node;
        }}
        className={clsx(styles.frame, styles.imageFrame, className)}
        {...sharedProps}>
        <span className={styles.imageScroll}>{children}</span>
        {button}
      </span>
    );
  }

  return (
    <div
      ref={(node) => {
        frameRef.current = node;
      }}
      className={clsx(styles.frame, styles.diagramFrame, className)}
      {...sharedProps}>
      {children}
      {button}
    </div>
  );
}
