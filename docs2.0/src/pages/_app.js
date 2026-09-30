import '../css/fonts.css'
import '../css/main.css'
import '../css/codemirror-custom.css'
import 'focus-visible'
import {Fragment, useEffect, useState} from 'react'
import {Header} from '@/components/Header'
import {Description, OgDescription, OgTitle, Title} from '@/components/Meta'
import Router from 'next/router'
import ProgressBar from '@badrap/bar-of-progress'
import Head from 'next/head'
import {ResizeObserver} from '@juggle/resize-observer'
import 'intersection-observer'
import {SearchProvider} from '@/components/Search'
import Script from 'next/script';


import posthog from 'posthog-js'
import {PostHogProvider} from 'posthog-js/react'

// Check that PostHog is client-side (used to handle Next.js SSR)
if (typeof window !== 'undefined') {
  posthog.init(process.env.NEXT_PUBLIC_POSTHOG_KEY, {
    api_host: process.env.NODE_ENV === 'development' ? '/ingest' : `${process.env.NEXT_PUBLIC_POSTHOG_HOST}/ingest`,
    ui_host: 'https://us.posthog.com',
    // Enable debug mode in development
    loaded: (posthog) => {
      if (process.env.NODE_ENV === 'development') posthog.debug()
    }
  })
}

if (typeof window !== 'undefined' && !('ResizeObserver' in window)) {
  window.ResizeObserver = ResizeObserver
}

const progress = new ProgressBar({
  size: 2,
  color: '#38bdf8',
  className: 'bar-of-progress',
  delay: 100,
})

// this fixes safari jumping to the bottom of the page
// when closing the search modal using the `esc` key
if (typeof window !== 'undefined') {
  progress.start()
  progress.finish()
}

Router.events.on('routeChangeStart', () => progress.start())
Router.events.on('routeChangeComplete', () => progress.finish())
Router.events.on('routeChangeError', () => progress.finish())

export default function App({Component, pageProps, router}) {
  let [navIsOpen, setNavIsOpen] = useState(false)

  useEffect(() => {
    if (!navIsOpen) return

    function handleRouteChange() {
      setNavIsOpen(false);
      posthog?.capture('$pageview')
    }

    Router.events.on('routeChangeComplete', handleRouteChange)
    return () => {
      Router.events.off('routeChangeComplete', handleRouteChange)
    }
  }, [navIsOpen])

  const Layout = Component.layoutProps?.Layout || Fragment
  const layoutProps = Component.layoutProps?.Layout
    ? {layoutProps: Component.layoutProps, navIsOpen, setNavIsOpen}
    : {}
  const meta = Component.layoutProps?.meta || {}
  const description =
    meta.metaDescription || meta.description || 'Documentation for Taxi - Describe and connect data.'
  let image = meta.ogImage ?? meta.imageUrl ?? meta.image
  image = image
    ? `https://taxilang.org${image.default?.src ?? image.src ?? image}`
    : `https://taxilang.org/api/og?path=${router.pathname}`
  // Docs pages and release notes have a markdown copy at `<path>.md`,
  // written by scripts/build-markdown.mjs.
  const hasMarkdown = /^\/(docs|changelog\/releases)(\/|$)/.test(router.pathname)

  return (
    <>
      <Title>{meta.metaTitle || meta.title}</Title>
      {meta.ogTitle && <OgTitle>{meta.ogTitle}</OgTitle>}
      <Description>{description}</Description>
      {meta.ogDescription && <OgDescription>{meta.ogDescription}</OgDescription>}
      <Head>
        <meta key="twitter:card" name="twitter:card" content="summary_large_image"/>
        <meta key="twitter:site" name="twitter:site" content="@orbitalapi"/>
        <meta key="twitter:image" name="twitter:image" content={image}/>
        <meta key="twitter:creator" name="twitter:creator" content="@orbitalapi"/>
        <meta
          key="og:url"
          property="og:url"
          content={`https://taxilang.org${router.pathname}`}
        />
        <meta key="og:type" property="og:type" content="article"/>
        <meta key="og:image" property="og:image" content={image}/>
        <link rel="alternate" type="application/rss+xml" title="RSS 2.0" href="/feeds/feed.xml"/>
        <link rel="alternate" type="application/atom+xml" title="Atom 1.0" href="/feeds/atom.xml"/>
        <link rel="alternate" type="application/json" title="JSON Feed" href="/feeds/feed.json"/>
        {hasMarkdown && (
          <link key="markdown" rel="alternate" type="text/markdown" href={`${router.pathname}.md`}/>
        )}
      </Head>
      <PostHogProvider client={posthog}>
        <SearchProvider>
            <Header
              showLogo={true}
              hasNav={Boolean(Component.layoutProps?.Layout?.nav)}
              navIsOpen={navIsOpen}
              onNavToggle={(isOpen) => setNavIsOpen(isOpen)}
              title={meta.title}
              showSearch={true}
              className="sm:px-6 md:px-8"
            />
          <Layout {...layoutProps}>
            <Component {...pageProps} />
          </Layout>
        </SearchProvider>
      </PostHogProvider>
    </>
  )
}
