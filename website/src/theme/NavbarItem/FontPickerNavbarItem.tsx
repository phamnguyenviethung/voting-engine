import {useCallback, useEffect, useState, type ReactNode} from 'react';
import DropdownNavbarItem from '@theme/NavbarItem/DropdownNavbarItem';
import {FONT_DEFAULT, FONT_OPTIONS, FONT_STORAGE_KEY, isFontId, type FontId} from '../../fonts';

type Props = {mobile?: boolean; position?: 'left' | 'right'};

// Reading-font dropdown. The saved choice is applied before first paint by the inline script in
// docusaurus.config.ts; this component only reflects it and handles changes.
export default function FontPickerNavbarItem({mobile, position}: Props): ReactNode {
  const [font, setFont] = useState<FontId>(FONT_DEFAULT);

  useEffect(() => {
    const current = document.documentElement.getAttribute('data-font');
    if (isFontId(current)) {
      setFont(current);
    }
  }, []);

  const select = useCallback((id: FontId) => {
    document.documentElement.setAttribute('data-font', id);
    try {
      localStorage.setItem(FONT_STORAGE_KEY, id);
    } catch {
      // Storage can be unavailable (private mode); the choice then lasts for this page view only.
    }
    setFont(id);
  }, []);

  return (
    <DropdownNavbarItem
      mobile={mobile}
      position={position}
      label={mobile ? 'Phông chữ' : 'Aa'}
      aria-label="Chọn phông chữ đọc"
      items={FONT_OPTIONS.map((option) => ({
        label: option.label,
        href: '#',
        style: {fontFamily: option.stack},
        className: font === option.id ? 'dropdown__link--active' : undefined,
        onClick: (event: {preventDefault: () => void}) => {
          event.preventDefault();
          select(option.id);
        },
      }))}
    />
  );
}
