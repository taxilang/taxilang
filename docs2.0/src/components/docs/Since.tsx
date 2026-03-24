import clsx from 'clsx'
import { TagIcon } from '@heroicons/react/24/outline'

type SinceProps = {
  version: string
}

export function Since({ version }: SinceProps) {
  return (
    <span className={clsx(
      'inline-flex items-center gap-1.5',
      'px-3 py-1.5',
      'rounded-full',
      'bg-gradient-to-r from-sky-500/10 to-cyan-500/10',
      'border border-sky-500/20',
      'text-sm font-medium',
      'text-sky-600 dark:text-sky-400',
      'not-prose'
    )}>
      <TagIcon className="h-4 w-4" aria-hidden="true" />
      <a target='_blank' href={`https://hub.docker.com/r/orbitalhq/orbital/tags?name=${version}`}><span>Available since {version}</span></a>
    </span>
  )
}
