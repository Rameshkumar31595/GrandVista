import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import { BrowserRouter } from 'react-router-dom';
import App from './App';
import StartupGate from './components/StartupGate';
import { AuthProvider } from './context/AuthContext';
import './styles/app.css';

createRoot(document.getElementById('root')).render(
  <StrictMode>
    <BrowserRouter>
      <StartupGate>
        <AuthProvider>
          <App />
        </AuthProvider>
      </StartupGate>
    </BrowserRouter>
  </StrictMode>,
);
