import { initializeApp } from "firebase/app";
import { indexedDBLocalPersistence, initializeAuth } from "firebase/auth";
import { initializeFirestore, persistentLocalCache, persistentSingleTabManager } from "firebase/firestore";

/**
 * The same Firebase project as the Android app, configured from desktop/.env at build time.
 * See ../docs/SYNC_SETUP.md.
 */
const env = import.meta.env;
const config = {
  apiKey: env.VITE_FIREBASE_API_KEY as string | undefined,
  projectId: env.VITE_FIREBASE_PROJECT_ID as string | undefined,
  appId: env.VITE_FIREBASE_APP_ID as string | undefined,
};

export const isConfigured = Boolean(config.apiKey && config.projectId && config.appId);

function start() {
  const app = initializeApp({ ...config, authDomain: `${config.projectId}.firebaseapp.com` });
  return {
    // No popup/redirect resolver: this PC only ever signs in anonymously, so the iframe that
    // Google sign-in would need is never loaded.
    auth: initializeAuth(app, { persistence: indexedDBLocalPersistence }),
    // Kept on disk, so the widgets show the lists straight away at start-up, online or not, and
    // edits made offline are sent when the connection returns.
    db: initializeFirestore(app, {
      localCache: persistentLocalCache({ tabManager: persistentSingleTabManager({}) }),
    }),
  };
}

export const firebase = isConfigured ? start() : null;
