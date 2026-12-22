package app.vela.ui.map

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import androidx.core.graphics.PathParser

/**
 * The signs on the pins and badges ([PlacePins], [StationBadges]) as vector paths, drawn for Vela on a grid of dp after the look of the pins on Google's map: the
 * same idea, size and place on the disc. No picture or font of Google's is in them. A key is the letter of the bundled icon font (or of the phone's font) that the
 * drawing stands for, or a small number where there is no letter. A sign without a drawing here is the font's letter.
 */
internal object PoiGlyphs {
    /** On a square of 26 dp around the middle of the disc. After a '|' comes what is cut out of it, after the next what is put back, and so on. */
    private val DRAWN: Map<Int, String> = mapOf(
        0xf1cc to "M10.2 11.4C10.4 8.9 11.4 7.4 13 7.4s2.6 1.5 2.8 4H17l1 6H8l1-6z|M11.1 11.4C11.3 9.4 12 8.4 13 8.4s1.7 1 1.9 3zM11 13.4h1c.2 1.3 1.8 1.3 2 0h1c-.2 1.5-1 2.2-2 2.2S11.2 14.9 11 13.4z", // bag, shop
        0xe53a to "M7 9h1v8h-1zM18 10h1v7h-1zM9 11.5a1.5 1.5 0 0 1 3 0a1.5 1.5 0 0 1 -3 0zM8 14h10v1h-10zM12 10c2.3 0 5 .5 6 2v2h-6z", // hotel
        0xea63 to "M13 6l3 4h-1.5l3.5 6h-4v2h-2v-2H8l3.5-6H10z", // park
        0x48 to "M9 7.4h2v4h4V7.4h2v10h-2v-4h-4v4H9z", // hospital
        0x2b to "M11 7h4v4h4v4h-4v4h-4v-4H7v-4h4z", // hospital in China
        0x271d to "M12 7h2v3h3v2h-3v7h-2v-7H9v-2h3z", // church
        0xe8d1 to "M8 7.7h10v1h-10zM7 9.4h12V10.7h-1v7H8v-7H7z|M10 14h3v1.7h-3zM15 14h2v3.7h-2z", // convenience store
        0xe54d to "M9 7.4h8v10h-8z|M10 7.4h1v1h-1zM10 9.4h1v2h-1zM10 13.4h1v2h-1zM10 16.4h1v1h-1zM15 7.4h1v1h-1zM15 9.4h1v2h-1zM15 13.4h1v2h-1zM15 16.4h1v1h-1z", // cinema
        0xeb45 to "M10 6.9h6q1 .1 1 1v1h-1V7.9h-6v1.8h2l2 2.5-2.5 2 2 4-1.5.7L10 14.4V18.9H8.5v-6l2.3-2H9.5Q8.8 10.7 8.8 9.9V7.9H10zM13 9.9a1 1 0 0 1 2 0a1 1 0 0 1 -2 0zM15 17.9a1 1 0 0 1 2 0a1 1 0 0 1 -2 0z", // golf
        0xe405 to "M11 7l7 3v6h-1v-5.3l-5-2.1V14h-1zM8 14a2 2 0 0 1 4 0a2 2 0 0 1 -4 0zM14 16a2 2 0 0 1 4 0a2 2 0 0 1 -4 0z", // music
        4 to "M9 7.4h2v2h1V7.4h2v2h1V7.4h2l-1 4h-6zM11 12.4h4l1 4q1.9.2 2 2H8q.1-1.8 2-2z", // historic place
        7 to "M12 6.4h2l1 7h2v1h-1v3h1v1H9v-1h1v-3H9v-1h2z", // monument
        6 to "M11.6 7h2v2h3l2 2-2 2h-3v6h-2v-6H7.6V9h4z", // street
        0xf1e8 to "M9 7h8v3.5q0 3.3-3 3.5v4h2v1h-6v-1h2v-4q-3-.2-3-3.5z|M10 8h6v2h-6z", // wine bar
        0xeb40 to "M9 8h8a1 1 0 0 1 1 1v8a1 1 0 0 1-1 1H9a1 1 0 0 1-1-1V9a1 1 0 0 1 1-1z|M9 11a1 1 0 0 1 2 0a1 1 0 0 1 -2 0zM12 13a1 1 0 0 1 2 0a1 1 0 0 1 -2 0zM15 15a1 1 0 0 1 2 0a1 1 0 0 1 -2 0z", // casino
        5 to "M11 7.9h4v4h-4zM8 13.9h4v4h-4zM14 13.9h4v4h-4z", // ruins in Japan
        12 to "M7 13a6 6 0 0 1 12 0a6 6 0 0 1 -12 0z|M9 13a4 4 0 0 1 8 0a4 4 0 0 1 -8 0z", // public office in Japan
        0xe412 to "M8 8h1v3h-1zM7 9h3v1h-3zM11 8h4l1 2h3v7H7v-5h3v-1h1z|M11 13a2 2 0 0 1 4 0a2 2 0 0 1 -4 0z", // camera with a plus, attraction
        0xea68 to "M12.2 6.9h1.5l1.1 1h-1.6v2.1h4.7l-.7.9v6.1h.7v1H8.1v-1H9v-6.1l-.9-.9h4.1z|M11 17v-2a2 2 0 0 1 4 0v2z", // event venue
        0xeb90 to "M8 8.7l3 .6v2l-3-.6zM15 7.2l3 .6v2l-3-.6zM13 12.3q1.4-2 3.5-2 1.8 0 3.5 1-1.5 2.6-4 2.5-1.7 0-3-1.5zM7 12.2h3c1.6 0 2.7 2.4 6 2.4 1.5 0 2.6-.7 3-1.3v3.7c-2 1.4-4.5 1.8-8 1.8v-2l-2-1v2l-2-1z|M15 11.7h1v1h-1zM17 11h1v1h-1z", // stadium
        0xe53e to "M7 8h12v2h-1v8l-1 1H9l-1-1v-8H7z|M9 9h8v9h-8z|M12 9.8h2v7h-2zM10 10.8h6v5.2h-6z|M11 12h1v.8h-1zM14 12h2v.8h-2zM10 14h2v.8h-2zM14 14h1v.8h-1z", // cash point
        0xef56 to "M10.8 6.1h5v1h-5zM10.8 8.4h5v1.2c0 1.1-.9 1.7-2 1.7s-2-.6-2.2-1.7zM8.5 12.8l1 1.2 1.7-1.7h3L12.1 15.8v-.6l-.8.7c-.3.3-.8.3-1.1 0L8.1 13.7c-.6-.8-.2-1.5.4-.9zM16.1 12.3h1q1 .1 1.2 1.2v5.2h-6.4V17.4h3.6v-1.2h-1.6z", // police
        0xe84f to "M13 7.5l6 2.9v1h-1v4H8v-4H7v-1zM7 16.4h12v1H7z|M9 11.4h3v2h-3zM14 11.4h3v2h-3zM10 13.4h1v2h-1zM15 13.4h1v2h-1z", // public building
        41 to "M13 6l5 4v8H8v-8z|M13 7.3l4 3.2V17H9v-6.5z|M12 9.7h2v6.3h-2zM10 11.7h6v2.2h-6z", // house with a cross, doctor and dentist
        42 to "M8 8h10v8l-5 3-5-3z|M12 10h2v6h-2zM10 12h6v2h-6z", // hospital in Japan
        46 to "M13 7l5 9H8l5-9V8.3L9.1 15.3H16.9L13 8.3zM8 10h10l-5 9-5-9 1.1 0.7L13 17.7 16.9 10.7H9.1z", // hospital in Israel
        44 to "M8 9q5-4 10 0-4 4 0 8-5 4-10 0 4-4 0-8z|M10 9.4q3-1.7 6 0-2.5 3.6 0 7.2-3 1.8-6 0 2-3.6 0-7.2z", // bank in Japan
        45 to "M13 6.6l6 4v1h-1v6h1v1H7v-1h1v-6H7v-1z|M10 11.6h2v6h-2zM14 11.6h2v6h-2z", // museum in Japan
        0xea36 to "M13 6.6l6 4v1h-1v6h1v1H7v-1h1v-6H7v-1z|M9 11.6h8v6h-8z|M11 12.6h.8l1.2 1.9 1.2-1.9h.8v4h-1v-1.6l-1 1.3-1-1.3V16.6h-1z", // museum
        0xf1ea to "M8 9.2c0-1.3 1.6-1.5 2.9-1.5.8 0 1.6.4 2 .3 1.2-.5 2.7-.4 3.1-.1-.8.3-1.7.2-2.4 1.2 1.8 1.2 2.6 3.1 2.7 5.4.9.9 1.6 1.5 1.8 2.3-.8-.1-1.2-.6-2-.6.2.8-.1 1.5-.5 1.8-.4-.7-.6-1.6-.5-3.1-.1-1.3-.9-2.7-3-3-.1 1 .3 1.7 1 2-1.7.1-2.8-1.3-3.1-2.9-1-.3-2-.8-2-1.8z", // aquarium
        0xead7 to "M9 7h1v11h-1zM10 7l2 2.4-.6 1L10 8zM14 7c1.5 1.4 3 3.2 3 5.2 0 1.6-1 2.9-2 4l1 1.9h-4l1-1.9c-1.2-1.2-2-2.4-2-4.1 0-2 1.6-3.7 3-5.1z|M14 10.5a.5 .5 0 0 1 1 0a.5 .5 0 0 1 -1 0z", // fishing
        0xe63d to "M8 9a1 1 0 0 1 2 0a1 1 0 0 1 -2 0zM16 9a1 1 0 0 1 2 0a1 1 0 0 1 -2 0zM8 11h2l1 4h-1v3H8v-3H7zM15.6 11h2.8l.6.6V15h-1v3h-2v-3h-1v-3.4zM12 8h2v10h-2z", // toilets
        0xeb3e to "M6.7 11.8a1.5 1.5 0 0 1 3 0a1.5 1.5 0 0 1 -3 0zM9 8.6C11.2 6.4 15 6.1 17.2 8.7 19.5 11.6 18.9 14.5 17 16.1L13.3 12.8 9.2 17 8.4 16.3 12.5 12.1z|M11.4 9.6Q13.2 8 14.7 7.9l1 .7-2.6 2.4zM14.4 12.3l2.4-2.8q1 .8.8 1.7-.5 1.6-1.9 2.7z", // beach, resort
        0xe3f7 to "M12 7.2L14.5 12 13 15h1l2-4 3 6H7z", // mountain
        0xe57d to "M7 8h12v8h-12z|M8 10a1 1 0 0 1 2 0a1 1 0 0 1 -2 0zM11 11h1v4h-1zM12.8 13a1.2 2 0 0 1 2.4 0a1.2 2 0 0 1 -2.4 0zM15.8 13a1.2 2 0 0 1 2.4 0a1.2 2 0 0 1 -2.4 0z|M13.5 13a.5 1 0 0 1 1 0a.5 1 0 0 1 -1 0zM16.5 13a.5 1 0 0 1 1 0a.5 1 0 0 1 -1 0z", // bank note
        0xe3e3 to "M12 11.3C10.9 8.6 10.9 6 13 6 15.1 6 15.1 8.6 14 11.3zM14.3 11.5C16.5 9.6 19 8.8 19.7 10.8 20.3 12.8 17.8 13.6 14.9 13.4zM14.8 13.8C17.3 15.3 18.8 17.4 17.1 18.7 15.4 19.9 13.9 17.8 13.2 15zM12.8 15C12.1 17.8 10.6 19.9 8.9 18.7 7.2 17.4 8.7 15.3 11.2 13.8zM11.1 13.4C8.2 13.6 5.7 12.8 6.3 10.8 7 8.8 9.5 9.6 11.7 11.5z|M11.1 13a1.9 1.9 0 0 1 3.8 0a1.9 1.9 0 0 1 -3.8 0z", // garden
        0xe158 to "M7 9h12l-6 6zM7 11l2 2-2 2zM19 11v4l-2-2zM7 17l3-3 3 3 3-3 3 3z", // post office
        0xe764 to "M9 14V8.5a.5.5 0 0 1 1 0V12h.7V7.4a.5.5 0 0 1 1 0v4h.8V6.5a.5.5 0 0 1 1 0v4.9h.8v-4a.5.5 0 0 1 1 0V12l.7.7v-1.2c0-.7.5-1.7 1-1.5s.6.7.3 1.1l-.3 1V16c0 3-2 4-4 4s-4-1-4-4z|M11 16a2 2 0 0 1 4 0a2 2 0 0 1 -4 0z", // Jain temple
        0xe50a to "M12.4 7.3a1.1 1.1 0 0 1 2.2 0a1.1 1.1 0 0 1 -2.2 0zM10 9.3H11.5l-1 4H8.9zM12.5 9.3h2.2l1 1.1h.8V9.3h1.1v9.1H16.5v-7h-1.9v2.2l1 4.8h-1.2l-1.1-4.5h-.3l-1 4.5h-1.3l1.3-6z", // trail
        0xea52 to "M8.9 8.5a1.5 1.5 0 0 1 3 0a1.5 1.5 0 0 1 -3 0zM14 8.5a1.5 1.5 0 0 1 3 0a1.5 1.5 0 0 1 -3 0zM7 12.5a1.5 1.5 0 0 1 3 0a1.5 1.5 0 0 1 -3 0zM16 12.5a1.5 1.5 0 0 1 3 0a1.5 1.5 0 0 1 -3 0zM8.9 16.5a1.5 1.5 0 0 1 3 0a1.5 1.5 0 0 1 -3 0zM14 16.5a1.5 1.5 0 0 1 3 0a1.5 1.5 0 0 1 -3 0zM11 13a2 2 0 0 1 4 0a2 2 0 0 1 -4 0zM10.1 17L8 12.5 10.1 8h5.8l2.1 4.5-2.1 4.5-.7-1 1.8-3.5L15.2 9h-4.4L9 12.5l1.8 3.5zM12.4 14.8h1.2V17l.5.8 1.8 1.2h-5.8l1.8-1.2.5-.8z|M9.9 8.5a.5 .5 0 0 1 1 0a.5 .5 0 0 1 -1 0zM15 8.5a.5 .5 0 0 1 1 0a.5 .5 0 0 1 -1 0zM8 12.5a.5 .5 0 0 1 1 0a.5 .5 0 0 1 -1 0zM17 12.5a.5 .5 0 0 1 1 0a.5 .5 0 0 1 -1 0zM9.9 16.5a.5 .5 0 0 1 1 0a.5 .5 0 0 1 -1 0zM15 16.5a.5 .5 0 0 1 1 0a.5 .5 0 0 1 -1 0z", // Ferris wheel
        0xeab3 to "M9 7h1v1h6V7h1v1l2 2h-2v5h1v1h1v1H7v-1h1v-1h1v-5H7l2-2z|M10 10h1v1h-1zM12 10h2v1h-2zM15 10h1v1h-1zM11 15v-1a2 2 0 0 1 4 0v1z", // Chinese gate
        0xeafb to "M8.3 8.5L10 7l3 3 3-3 1.7 1.5L14 12v1h2v1h-2v1h2v1h-2v2h-2v-2h-2v-1h2v-1h-2v-1h2v-1z", // bank, yuan
        0x20a9 to "M8 8h2l1 5.5L12 8h2l1 5.5L16 8h2l-2 10h-2l-1-5-1 5h-2zM7 10h12v1h-12z", // bank, won
        0xea15 to "M17 8l-1.5 1c-2-1.8-4.8-1-5.3 2H14v1h-4v1h3v1h-2.7c.7 2.3 3.3 2.8 5.2 1l1.5 1c-3 3.2-7.8 2.5-8.8-2H7v-1h1v-1H7v-1h1.2C9 6.5 14 4.7 17 8z", // bank, euro
        0xe227 to "M12 7h2v1.2h-2zM12 17.8h2v1.2h-2zM17 11h-2q-.2-1-2-1t-2 1 2 1c2.5 0 4 1.5 4 3s-1.5 3-4 3-4-1.2-4-3h2q.2 1 2 1t2-1-2-1c-2.5 0-4-1.3-4-3s1.6-3 4-3 4 1.3 4 3z", // bank, dollar
        0xea55 to "M9 8.5a1.5 1.5 0 0 1 3 0a1.5 1.5 0 0 1 -3 0zM11.5 8h5l.6.5-.6.5-.7-.4-.6.4-.6-.4-.6.4h-2.5zM8 17v-2.3q.2-.6 1-.8l1-2.9h6l1 2.9q.8.2 1 .8V17h-1v1a1 1 0 0 1-2 0v-1h-4v1a1 1 0 0 1-2 0v-1z|M11 12h4l.5 2h-5zM9 16a1 1 0 0 1 2 0a1 1 0 0 1 -2 0zM15 16a1 1 0 0 1 2 0a1 1 0 0 1 -2 0z", // car rental
        0xe532 to "M12 6h2v1h2v1h1v3.7l1 .4-1 1.9v3l2-1v1c-1 .8-2 1-3 1-2.4 0-4-2-6-2-1 0-2 .3-3 1v-1c.6-.5 1.2-.9 2-1v-1l-1-1.9 1-.4V8h1V7h2zM8.2 17.3c2-.8 3.6-.7 5.1.5 1 .8 1.7.9 2.6 1L15 20c-1.5-.4-2.5-1-3.7-1.7-1-.5-1.7-.4-2.6 0z|M11 8h4v1h1v2l-3-1-3 1V9h1z", // boating
        0xe91d to "M9 8.7a1.5 1.8 0 0 1 3 0a1.5 1.8 0 0 1 -3 0zM14 8.7a1.5 1.8 0 0 1 3 0a1.5 1.8 0 0 1 -3 0zM6 11.7a1.6 1.6 0 0 1 3.2 0a1.6 1.6 0 0 1 -3.2 0zM16.8 11.7a1.6 1.6 0 0 1 3.2 0a1.6 1.6 0 0 1 -3.2 0zM13 12c2 0 2.5 1.8 4 2.6 1 .6 1 1.2 1 1.4 0 1.4-2.5 2-5 2s-5-.6-5-2c0-.2 0-.8 1-1.4 1.5-.8 2-2.6 4-2.6z", // zoo
        2 to "M9.6 8h1.1c-.6.8-.7 1.3-.1 2.1.7 1 .4 2.1 0 2.9h-1.3c.6-.7.9-1.3.4-2.1-.6-.9-1-1.9-.1-2.9zM12.6 8h1.1c-.6.8-.7 1.3-.1 2.1.7 1 .4 2.1 0 2.9h-1.3c.6-.7.9-1.3.4-2.1-.6-.9-1-1.9-.1-2.9zM15.6 8h1.1c-.6.8-.7 1.3-.1 2.1.7 1 .4 2.1 0 2.9h-1.3c.6-.7.9-1.3.4-2.1-.6-.9-1-1.9-.1-2.9zM7 14h2c.8 1.3 2.2 2 4 2s3.2-.7 4-2h2c0 2-2.5 4-6 4s-6-2-6-4z", // hot spring
        11 to "M9 8h1v9h-1zM16 8h1v9h-1zM11 9h1v4h-1zM14 9h1v4h-1zM8 13h10v2h-10zM8 16h3v1h-3zM15 16h3v1h-3zM10 8c.3 2 1 3.1 3 3.1s2.7-1.1 3-3.1v2.3c-.5 1.2-1.5 1.6-3 1.6s-2.5-.4-3-1.6z", // bridge
        17 to "M13 6c1.5 1.4 3 2.8 3 4.8 0 1.5-.8 2.5-2 3.5V15l4 2v1H8v-1l4-2v-.7c-1.2-1-2-2-2-3.5 0-2 1.5-3.4 3-4.8zM9 8v2.5c0 1.5.8 2.6 2 3.7l-1 .8c-1.3-1.2-2-2.5-2-4.5 0-1 .4-1.9 1-2.5zM17 8c.6.6 1 1.5 1 2.5 0 2-.7 3.3-2 4.5l-1-.8c1.2-1.1 2-2.2 2-3.7z|M12 8v4q-1-1-1-2t1-2zM14 8q1 1 1 2t-1 2z", // Sikh temple
        0xe546 to "M10 8h4q1 0 1 1v8h1v1H8v-1h1V9q0-1 1-1zM17 9h1v4.2c0 1.2-1 1.8-2 1.8h-1v-1h1q.9-.1 1-1h-1v-3h1z|M11 10h2v3h-2z", // fuel
        0xe40a to "M13.4 7c3.3 0 6 2.6 6 6s-2.7 6-5.5 6c-2.3 0-3.5-1.5-3.5-3.4 0-2 1-2.1 1-3.3 0-.6-.6-.8-1.2-.5-.8.5-1 .9-1.6.8C7.8 12.5 7.4 11.7 7.4 10.9 7.4 9 10 7 13.4 7z|M9.4 10a1 1 0 0 1 2 0a1 1 0 0 1 -2 0zM12.4 9.5a1 1.5 0 0 1 2 0a1 1.5 0 0 1 -2 0zM15.4 11.5a1 1.5 0 0 1 2 0a1 1.5 0 0 1 -2 0zM15.4 15a1 1 0 0 1 2 0a1 1 0 0 1 -2 0zM12.4 16a1 1 0 0 1 2 0a1 1 0 0 1 -2 0z", // art gallery
        0xea66 to "M7 10q3 1.7 6 0v4.2c0 1.6-1.2 2.8-3 2.8s-3-1.2-3-2.8zM13 7q3 1.8 6 0v3.8c0 2-1.5 3.2-3.2 3.2-.8 0-1.4-.3-1.8-.7V11h1v-1h-1v-1h-1z|M8 13h1v1h-1zM11 13h1v1h-1zM17 10h1v1h-1z", // theater
        0xeab2 to "M10 11h1v-1a2 2 0 0 1 4 0v1h1v6h-2v-2.5q-.1-1.4-1-1.5-.9.1-1 1.5V17h-2zM7 17v-6q1-1.9 2 0v6zM17 17v-6q1-1.9 2 0v6z", // temple, mosque
        0xe56c to "M8 8h1v3.5h1V8h1v3.5h1V8h1v3.5c0 1.5-1 2.5-2 2.5v5h-1v-5c-1 0-2-1-2-2.5zM17 8v11h-1v-5h-2v-3.5c0-1.6 1.2-2.5 3-2.5z", // restaurant
        0xe540 to "M8 7h10v1l-4 5v5h2v1h-6v-1h2v-5L8 8z|M9.3 8h7.4L15 10h-4z", // bar
        0xe541 to "M8 8h8.5q2.5.2 2.5 2.5v1q0 2.5-2.5 2.5H16c-.7 1.3-1.7 2-3 2h-2c-2 0-3-2-3-4zM8 17h10v1h-10z|M16 9.5h1l.5.5v2l-.5.5h-1z", // cafe
        0xea19 to "M7 9h2q1.7.1 3 1v8q-1.3-.9-3-1H7zM14 10q1.3-.9 3-1h2v8h-2q-1.7.1-3 1z", // library
        0xe550 to "M7 9h6l1-2h2l-1 2h4l-3 5 2 4H8l2-4z", // pharmacy
        0xe8cc to "M7.8 7.5H10l1 2h7l-1 4h-5v.7h4.2v1.1H10.6L9.3 8.5H7.8zM9.9 17.3a1.1 1.1 0 0 1 2.2 0a1.1 1.1 0 0 1 -2.2 0zM14.9 17.3a1.1 1.1 0 0 1 2.2 0a1.1 1.1 0 0 1 -2.2 0z", // supermarket
        15 to "M7.5 13a5.5 5.5 0 0 1 11 0a5.5 5.5 0 0 1 -11 0z|M8.6 13a4.4 4.4 0 0 1 8.8 0a4.4 4.4 0 0 1 -8.8 0z|M12 7h2v12h-2zM7 12h12v2h-12zM16.7 8.2 17.8 9.3 9.3 17.8 8.2 16.7zM17.8 16.7 16.7 17.8 8.2 9.3 9.3 8.2zM10 13a3 3 0 0 1 6 0a3 3 0 0 1 -6 0zM17.9 13a1.1 1.1 0 0 1 2.2 0a1.1 1.1 0 0 1 -2.2 0zM16.1 17.2a1.1 1.1 0 0 1 2.2 0a1.1 1.1 0 0 1 -2.2 0zM11.9 19a1.1 1.1 0 0 1 2.2 0a1.1 1.1 0 0 1 -2.2 0zM7.7 17.2a1.1 1.1 0 0 1 2.2 0a1.1 1.1 0 0 1 -2.2 0zM5.9 13a1.1 1.1 0 0 1 2.2 0a1.1 1.1 0 0 1 -2.2 0zM7.7 8.8a1.1 1.1 0 0 1 2.2 0a1.1 1.1 0 0 1 -2.2 0zM11.9 7a1.1 1.1 0 0 1 2.2 0a1.1 1.1 0 0 1 -2.2 0zM16.1 8.8a1.1 1.1 0 0 1 2.2 0a1.1 1.1 0 0 1 -2.2 0z|M11 13a2 2 0 0 1 4 0a2 2 0 0 1 -4 0z", // wheel of dharma
        16 to "M8 8h10v2h-1v7h-2v-3h-4v3H9v-7H8z|M11 10h4v2h-4z", // Shinto shrine
        0xe80c to "M13 7l7 4-1 .6V17h-1v-4.7L13 15l-7-4zM9 14.2l4 2.3 4-2.3v3c-.5 1-2 1.3-4 1.3s-3.5-.3-4-1.3z", // school
        0x6587 to "M12 7h2v2h5v2h-2.3c-.4 1.6-1 2.9-2 4.1.8.6 2 .9 3.3.9v2c-2 0-3.7-.3-5-1.2-1.3.9-3 1.2-5 1.2v-2c1.3 0 2.5-.3 3.3-.9-1-1.2-1.6-2.5-2-4.1H7V9h5z|M11.4 11h3.3c-.3 1.3-.8 2.2-1.7 3-.8-.8-1.3-1.7-1.6-3z", // school in Japan and China
        0x950 to "M13 6.6l1 1.2c0 .5-.4.9-1 .9s-1-.4-1-.9zM10 8.6h1.2c.5.7 1 1 1.8 1s1.3-.3 2-1l1 .9c-.8.8-1.7 1.1-3 1.1S10.7 10.1 10 8.6zM6.1 13.6h.8c.5 2.3 2 3.8 4 3.8 1.3 0 2-.8 2-1.9 0-.7-.3-1.1-.7-1.5L10 16.1 9.3 14.6c1.6-.5 2.2-.9 2.2-1.8 0-1.1-1.7-1.2-3.7-.7l-.6-1.2c2.6-.4 4.7-.3 5.2 1.9.8-.3 1.5-.5 2.6-.6v1c-.8.1-1.2.3-1.6.7.5.6.8 1.3.8 2.2 0 2-1.5 3.2-3.6 3.2C8 19.3 6 17.2 6.1 13.6zM14.7 14.1a2.6 3.5 0 0 1 5.2 0a2.6 3.5 0 0 1 -5.2 0z|M15.8 14a1.5 2.2 0 0 1 3 0a1.5 2.2 0 0 1 -3 0z", // Hindu temple
        0xe539 to "M12 7.9a1 1 0 0 1 2 0v3l5 3v1l-5-1v2l2 2v1l-2-1h-2l-2 1v-1l2-2v-2l-5 1v-1l5-3z", // airport
        9 to "M12 7l2 4h-1l2 4h-2v1h3v-3h1v3h1v2H8v-2h3v-1H9l2-4h-1z", // cemetery
        50 to "M10.9 6.2h4.2v1.4h1q.7.1.7.8v3.4l1.3.5-.9 2.9H8.9L8 12.3l1.3-.5V8.4q0-.7.7-.8h.9zM6.4 15.1h13.2v1.3h-13.2zM8 17.8h10v1.4h-10z|M10.9 9.2h4.2v1.5l-2.1-.7-2.1.7z", // badge: ferry
        51 to "M13 6.5c3.5 0 5.5.6 5.5 3.5v5.5c0 1.5-1 2.6-2.5 2.6v-2.3q0-1.3-1.3-1.3h-3.4q-1.3 0-1.3 1.3v2.3c-1.5 0-2.5-1.1-2.5-2.6V10c0-2.9 2-3.5 5.5-3.5zM11.1 15.5h3.7v4h-3.7z|M8.9 9.5h8.3v3.5h-8.3z", // badge: monorail
        52 to "M9.3 6.5h7.4q1.8.1 1.8 1.8v6l1.5-.4v1.5L6 18.6v-1.5l3.5-.8V15.5q-2-.1-2-1.9V8.3q0-1.7 1.8-1.8z|M9 8.5h3.5v3h-3.5zM13.5 8.5h3.5v3h-3.5zM12 15.5h2l-2 .5z", // badge: funicular
        53 to "M6 9.1l14-3.2v1.5l-6.5 1.4v2.7h2.8q2.2.1 2.2 2.2v4.6q0 2.2-2.2 2.2H9.7q-2.2 0-2.2-2.2v-4.6q0-2.2 2.2-2.2h2.8V9L6 10.5z|M9 13.5h3.5v3h-3.5zM13.5 13.5h3.5v3h-3.5z", // badge: cable car
        54 to "M7.6 7.8h2.9l2.5 7 2.5-7h2.9v10.4h-2.2v-7.3l-2.6 7.3h-1.2l-2.6-7.3v7.3H7.6z", // badge: metro
        55 to "M9.5 8.2l1-.3 4 3.6 3-.8c1.2-.3 1.6 1.3.5 1.7L9.2 14.8 7.6 12l.8-.2 1.1.9 2-.6zM8 16.8h10v1h-10z", // badge: airport terminal
    )
    /** Older drawings on a 24 unit square, overlaps cut out (even-odd). */
    private val OLDER: Map<Int, String> = mapOf(
        1 to "M12 3l7 14h2v3H3v-3h2zM12 9.5L8.5 17h7z", // camping
        3 to "M3 4h3.2c0 4 2.5 6.3 5.8 6.3S17.8 8 17.8 4H21c0 5-3 8.5-7.4 9.3V20h-3.2v-6.7C6 12.5 3 9 3 4z", // fire
        8 to "M8 4L2.5 8l2.7 3.6L7 10.4V20h10v-9.6l1.8 1.2L21.5 8 16 4c-.8 2.7-7.2 2.7-8 0z", // tee
        10 to "M10.5 4h3v12H20v3.5H4V16h6.5z", // gravejp
        13 to "M12 2.5a9.5 9.5 0 1 0 0.1 0zM12 4.5a7.5 7.5 0 1 0 0.1 0zM12 7a5 5 0 1 0 0.1 0zM12 9.2a2.8 2.8 0 1 0 0.1 0z", // rings
        14 to "M12 2l3.5 3H17v2h-1v3h1v2h-1v7.5h1.5V22h-11v-2.5H8V12H7v-2h1V7H7V5h1.5zM10.5 7v3h3V7z", // lighthouse
        18 to "M4 5h9.2v5.7h4.1V5H20v8.2h-6.8v4.1H20V20h-9.2v-6.8H6.7V20H4v-9.3h6.8v-3H4z", // manji
    )

    fun has(key: Int): Boolean = key in DRAWN || key in OLDER

    /** Draws [key] around ([cx], [cy]) with [dp] px to a dp; false when it has no drawing. */
    fun draw(canvas: Canvas, key: Int, cx: Float, cy: Float, dp: Float, color: Int): Boolean {
        val older = OLDER[key]
        val ink = Path()
        (DRAWN[key] ?: older ?: return false).split('|').forEachIndexed { i, d ->
            val part = PathParser.createPathFromPathData(d) ?: return false
            if (i == 0) ink.set(part) else ink.op(part, if (i % 2 == 1) Path.Op.DIFFERENCE else Path.Op.UNION)
        }
        if (older != null) ink.fillType = Path.FillType.EVEN_ODD
        val middle = if (older != null) 12f else 13f
        val scale = if (older != null) dp * 1.08f / 1.75f else dp
        ink.transform(Matrix().apply { setTranslate(-middle, -middle); postScale(scale, scale); postTranslate(cx, cy) })
        canvas.drawPath(ink, Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color })
        return true
    }
}
