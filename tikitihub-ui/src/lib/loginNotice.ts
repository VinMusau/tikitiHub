/** Router state other pages pass when sending the user to /login, e.g. Register after a successful signup. */
export interface LoginLocationState {
  notice?: string;
}

// Not "account created": the API answers the same way for an email that is already registered.
export const REGISTERED_NOTICE = 'Registration received. Check your email for a verification link, then sign in here.';
