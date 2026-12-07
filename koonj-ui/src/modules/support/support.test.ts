import { afterEach, describe, expect, it, vi } from 'vitest'
import { diagnostics, issueHref } from './SupportPage'

describe('support links', () => {
  afterEach(() => vi.unstubAllGlobals())
  it('keeps the project ID out of public GitHub issues', () => {
    vi.stubGlobal('window', { location: { pathname: '/support' }, innerWidth: 1280, innerHeight: 800 })
    vi.stubGlobal('navigator', { userAgent: 'TestBrowser/1.0' })
    const url = new URL(issueHref('bug'))
    expect(url.origin + url.pathname).toBe('https://github.com/atmenterprise/koonj-cli/issues/new')
    expect(url.searchParams.get('body')).toContain('TestBrowser/1.0')
    expect(url.searchParams.get('body')).not.toContain('Project ID')
    expect(diagnostics('secret-project', true).map(([name]) => name)).toContain('Project ID')
    expect(diagnostics('secret-project', false).flat()).not.toContain('secret-project')
  })
})
