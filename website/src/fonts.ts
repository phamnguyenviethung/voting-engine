// Reading fonts selectable from the navbar. The `id` is the value of <html data-font="...">;
// the matching CSS variables live in src/css/custom.css. Keep both in sync.
export const FONT_STORAGE_KEY = 'votee-font';

export const FONT_OPTIONS = [
  {id: 'google-sans', label: 'Google Sans (Mặc định)', stack: "'Google Sans Variable', system-ui, sans-serif"},
  {id: 'inter-serif', label: 'Inter + serif', stack: "'Inter Variable', system-ui, sans-serif"},
  {id: 'inter', label: 'Inter', stack: "'Inter Variable', system-ui, sans-serif"},
  {id: 'be-vietnam-pro', label: 'Be Vietnam Pro', stack: "'Be Vietnam Pro', system-ui, sans-serif"},
  {id: 'roboto', label: 'Roboto', stack: "'Roboto Variable', system-ui, sans-serif"},
] as const;

export type FontId = (typeof FONT_OPTIONS)[number]['id'];
export const FONT_DEFAULT: FontId = 'google-sans';

export function isFontId(value: string | null): value is FontId {
  return FONT_OPTIONS.some((font) => font.id === value);
}
