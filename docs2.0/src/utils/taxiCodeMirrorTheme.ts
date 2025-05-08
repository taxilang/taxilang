import { EditorView } from '@codemirror/view';
import { Extension } from '@codemirror/state';
import { oneDark } from '@codemirror/theme-one-dark';

// Create a custom theme that extends oneDark but with a custom background color
export const taxiDarkTheme = (): Extension => {
  // Get the existing oneDark theme
  const baseTheme = oneDark;
  
  // Add our custom background styles
  const customBackground = EditorView.theme({
    '&': {
      backgroundColor: 'rgba(30, 41, 59, 0.6) !important',
    },
    '.cm-gutters': {
      backgroundColor: 'rgba(30, 41, 59, 0.8) !important',
      borderRight: '1px solid rgba(30, 41, 59, 1)',
    },
    '.cm-activeLineGutter': {
      backgroundColor: 'rgba(30, 41, 59, 1) !important',
    }
  });
  
  // Combine the base theme with our customizations
  return [baseTheme, customBackground];
};