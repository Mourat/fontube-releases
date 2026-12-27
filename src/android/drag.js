/** Shorter movements are taps */
const START = 10

/**
 * Follows a finger that moves up or down.
 * @param {HTMLElement} element
 * @param {{
 *   canStart: (direction: 1 | -1, target: Element) => boolean, 1 is down
 *   onMove: (distance: number) => void,
 *   onEnd: (distance: number, speed: number) => void, speed in pixels per millisecond
 * }} handlers
 */
export function followDrag(element, { canStart, onMove, onEnd }) {
  /** @type {{x: number, y: number, target: Element, isActive: boolean, last: {y: number, time: number}[]} | null} */
  let drag = null

  // All of them on the way down: the areas for a double tap at both sides of the video keep the events for themselves
  element.addEventListener('touchstart', ({ touches, target }) => {
    if (touches.length > 1) {
      if (drag?.isActive) { onEnd(0, 0) }
      drag = null
      return
    }
    const { clientX: x, clientY: y } = touches[0]
    drag = { x, y, target, isActive: false, last: [] }
  }, { passive: true, capture: true })

  element.addEventListener('touchmove', (event) => {
    if (!drag) { return }
    const { clientX, clientY } = event.touches[0]
    const distance = clientY - drag.y

    if (!drag.isActive) {
      const across = Math.abs(clientX - drag.x)
      if (Math.max(Math.abs(distance), across) < START) { return }
      if (across > Math.abs(distance) || !canStart(distance > 0 ? 1 : -1, drag.target)) {
        drag = null
        return
      }
      drag.isActive = true
      drag.y = clientY
    }

    // No scroll and no click at the end
    if (event.cancelable) { event.preventDefault() }
    drag.last = [...drag.last, { y: clientY, time: event.timeStamp }].slice(-4)
    onMove(clientY - drag.y)
  }, { passive: false, capture: true })

  const end = (event) => {
    if (drag?.isActive) {
      // For the player it would be a tap
      event.stopPropagation()
      const [first] = drag.last
      const last = drag.last.at(-1)
      const wasHeld = event.timeStamp - last.time > 80
      const speed = wasHeld || last.time === first.time ? 0 : (last.y - first.y) / (last.time - first.time)
      onEnd(event.type === 'touchcancel' ? 0 : last.y - drag.y, event.type === 'touchcancel' ? 0 : speed)
    }
    drag = null
  }
  element.addEventListener('touchend', end, true)
  element.addEventListener('touchcancel', end, true)
}
