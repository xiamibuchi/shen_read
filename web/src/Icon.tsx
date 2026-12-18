import { iconPaths, type ShenIconName } from './icons.generated';

/** Uses the same outline paths and stroke as the Android interface. */
export function Icon({ name }: { name: ShenIconName }) {
  return <svg className="ui-icon" viewBox="0 0 28 28" fill="none" stroke="currentColor" strokeWidth="1.8" aria-hidden="true" focusable="false"><path d={iconPaths[name]} /></svg>;
}
