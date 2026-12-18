import { createRoot } from 'react-dom/client';
import { App } from './App';
import './style.css';
import { applyWebTheme, webTheme } from './web-theme';

applyWebTheme(webTheme());
createRoot(document.getElementById('root')!).render(<App />);
