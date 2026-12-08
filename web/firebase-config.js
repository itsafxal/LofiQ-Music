/**
 * LofiQ Public Firebase Web Client Configuration
 * Project: sargamify-4e87c
 *
 * Security is enforced server-side via firestore.rules:
 *  - Public clients may only create deduplicated daily receipts + +1 increments.
 *  - Only verified owner authentication (itsafxal07@gmail.com) may read analytics.
 *
 * Configure `apiKey` (and optional `appId`) from Firebase Console ->
 * Project Settings -> Your apps (Web app) before production deployment,
 * or enter them once inside the /analytics owner sign-in setup drawer.
 */
(function (globalScope) {
  const LOFIQ_FIREBASE_CONFIG = {
    apiKey: 'AIzaSyBm9UHAQTTOhgz231S7LIHZ1zCY8RZ35mI',
    authDomain: 'sargamify-4e87c.firebaseapp.com',
    projectId: 'sargamify-4e87c',
    storageBucket: 'sargamify-4e87c.firebasestorage.app',
    messagingSenderId: '73682493381',
    appId: '1:73682493381:web:70a465dffddd38c844b5ac',
    measurementId: 'G-2N4JCDTPC7'
  };

  globalScope.LOFIQ_FIREBASE_CONFIG = LOFIQ_FIREBASE_CONFIG;
  globalScope.LOFIQ_ANALYTICS_OWNER_EMAIL = 'itsafxal07@gmail.com';
  globalScope.LOFIQ_TELEMETRY_ENDPOINT = 'https://www.lofiq.in/api/track';
})(typeof window !== 'undefined' ? window : globalThis);
