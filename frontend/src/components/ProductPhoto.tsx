/**
 * A product's photo from the marketplace library (/product-images/<key>.webp), or a calm placeholder
 * with the product's initial when it has none. Always square, so grids line up.
 */
export function ProductPhoto({ imageKey, name, className = '' }: { imageKey?: string | null; name: string; className?: string }) {
  if (imageKey) {
    return (
      <img
        src={`/product-images/${imageKey}.webp`}
        alt={name}
        loading="lazy"
        width={800}
        height={800}
        className={`aspect-square w-full rounded-md bg-stone-100 object-cover ${className}`}
      />
    )
  }
  return (
    <div
      aria-hidden="true"
      className={`flex aspect-square w-full items-center justify-center rounded-md bg-gradient-to-br from-stone-100 to-stone-200 text-3xl font-semibold text-stone-400 ${className}`}
    >
      {name.trim().charAt(0).toUpperCase() || '·'}
    </div>
  )
}
