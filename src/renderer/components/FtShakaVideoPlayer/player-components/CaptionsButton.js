import shaka from 'shaka-player'

/** Turns the subtitles on and off, as in the YouTube app. The language is chosen in the gear */
export class CaptionsButton extends shaka.ui.Element {
  /**
   * @param {() => void} toggle
   * @param {HTMLElement} parent
   * @param {shaka.ui.Controls} controls
   */
  constructor(toggle, parent, controls) {
    super(parent, controls)

    /** @private */
    this.button_ = document.createElement('button')
    this.button_.classList.add('captions-button')
    // eslint-disable-next-line no-new
    new shaka.ui.Icon(this.button_, shaka.ui.Enums.MaterialDesignSVGIcons.CLOSED_CAPTIONS)
    this.parent.appendChild(this.button_)

    this.eventManager.listen(this.button_, 'click', toggle)
    for (const name of ['textchanged', 'trackschanged', 'unloading']) {
      this.eventManager.listen(this.player, name, () => this.update_())
    }

    this.update_()
    this.updateLocalizedStrings()
  }

  /** @private */
  update_() {
    const tracks = this.player.getTextTracks()
    this.button_.disabled = tracks.length === 0
    this.button_.ariaPressed = String(tracks.some(({ active }) => active))
  }

  /** @override */
  updateLocalizedStrings() {
    this.button_.ariaLabel = this.localization.resolve('CAPTIONS')
  }
}
