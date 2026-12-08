import { Component, type ErrorInfo, type ReactNode } from 'react';

interface Props {
  /** When this changes (e.g. the route), a shown error is cleared and the children render again. */
  resetKey: string;
  children: ReactNode;
}

interface State {
  hasError: boolean;
  key: string;
}

/**
 * Catches a page that fails to load or render, most often a code chunk that couldn't be fetched (offline,
 * or a new deploy replaced it), and offers a reload instead of leaving the whole app blank.
 */
export default class PageErrorBoundary extends Component<Props, State> {
  state: State = { hasError: false, key: this.props.resetKey };

  static getDerivedStateFromProps(props: Props, state: State): Partial<State> | null {
    return props.resetKey !== state.key ? { hasError: false, key: props.resetKey } : null;
  }

  static getDerivedStateFromError(): Partial<State> {
    return { hasError: true };
  }

  componentDidCatch(error: Error, info: ErrorInfo) {
    console.error('Page failed to load:', error, info.componentStack);
  }

  render() {
    if (!this.state.hasError) return this.props.children;

    return (
      <div className="max-w-md mx-auto py-24 px-6 text-center" role="alert">
        <h1 className="text-lg font-bold text-gray-900">This page couldn't load</h1>
        <p className="mt-2 text-sm text-gray-600">Check your connection and try again.</p>
        <button
          type="button"
          onClick={() => window.location.reload()}
          className="mt-6 px-5 py-2.5 bg-indigo-600 hover:bg-indigo-700 text-white text-sm font-bold rounded-xl cursor-pointer"
        >
          Reload
        </button>
      </div>
    );
  }
}
