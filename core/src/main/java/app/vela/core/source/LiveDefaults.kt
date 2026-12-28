package app.vela.core.source

/**
 * The compiled rules of the crowd, fuel and parking sites; the signed calibration (`sources.<key>.<name>`) replaces them
 * one by one. `boxes` = where a source may be asked at all, `breaker` = its health record, `switch` = its switch in the settings when that is
 * not its own key, `rows` = what stands right before its list (`^` = the reply is the list).
 */
internal object LiveDefaults {
    private const val EUROPE = "35,-10,59,20"
    private const val AMERICA = "18,-170,60,-52"

    private val BUSY = mapOf(
        // The usual week, 24 shares of it per day. The same key, shape and nearly the same numbers in copies of 2024-09, 2025-07 and 2026-07.
        "yandexweek" to mapOf(
            "breaker" to "YANDEX", "switch" to "yandex", "hosts" to "yandex.com,www.yandex.com,yandex.ru,yandex.com.tr,yandex.eu", "digits" to "4",
            "url" to "https://yandex.com/maps/?text={NAME}&ll={LNG},{LAT}&z=16", "mark" to "class=\"state-view\"",
            // Where nearly every place has a week: Turkey, Russia to Central Asia, the Caucasus, Belarus, Serbia, the Emirates. Elsewhere only malls.
            "always" to "35.8,25.6,42.2,44.9;41.2,37.0,77,180;50,27.5,70,60;37,55.5,56,88;38.4,40.0,43.6,50.5;51.2,23.1,56.2,32.8;42.2,18.8,46.2,23.0;22.6,51.0,26.2,56.4",
            "kinds" to "mall,shopping cent,department store",
            "items" to "stack.0.results.items|stack.0.response.items", "week" to "histogramData", "open" to "workingTime",
            "name" to "title", "lng" to "coordinates.0", "lat" to "coordinates.1", "address" to "address", "phones" to "phones", "phone" to "value|number",
        ),
        "affluences" to mapOf(
            "breaker" to "AFFLUENCES", "hosts" to "api.affluences.com", "boxes" to "35,-10,49.85,20;49.85,1.5,51.1,20;51.1,2,59,20", "digits" to "3", "timeoutMs" to "8000", // not the British Isles: nobody is counted there
            "url" to "https://api.affluences.com/app/v3/sites/map#{\"latitude\":{LAT},\"longitude\":{LNG}}", "mark" to "\"results\":[", "rows" to "\"results\"",
            "kinds" to "librar,museum,gallery,monument,university,pool,swim,aquatic,amusement,attraction,biblioth,bibliotec,mediath,médiath,musée,musee,museo,museu,piscin",
            "names" to "primary_name,concat_name", "lat" to "location.coordinates.latitude", "lng" to "location.coordinates.longitude", "address" to "location.address.route",
            "city" to "location.address.city", "zip" to "location.address.zip_code", "zone" to "time_zone",
            "level" to "affluence_precision_level", "counted" to "HIGHEST", // anything else is their guess, not a counter
            "closed" to "closed", "now" to "current_forecast", "opened" to "opened", "fill" to "occupancy", "wait" to "waiting_time",
        ),
        // The list has every club (1.1 MB, 125 KB packed), the club's page the people counted in it. The same field in copies of 2024 to 2026.
        "crunch" to mapOf(
            "breaker" to "CRUNCH", "hosts" to "www.crunch.com", "boxes" to "$AMERICA;8,-86,11.3,-82.5", "names" to "crunch", "timeoutMs" to "12000",
            "urlList" to "https://www.crunch.com/crunch_core/clubs", "markList" to "\"occupancy_status\"", "rows" to "^", "id" to "slug", "name" to "name", "ok" to "status=open",
            "lat" to "latitude", "lng" to "longitude", "address" to "address.address_1", "phone" to "phone",
            "url" to "https://www.crunch.com/locations/{ID}", "mark" to "current_occupancy", "people" to "current_occupancy", "room" to "max_occupancy", "word" to "occupancy_status",
            "maxRoom" to "1500", // 5,000 at one club: a number nobody ever set
            "words" to "light=0-45,moderate=10-75,active=35-110,full=60-200",
        ),
        // The gyms' own software; any other chain on it is one more entry. Its maker describes the counter as public where the gym allows it.
        "magicline" to gyms("MAGICLINE", "rsg-group.api.magicline.com", "mcfit,john reed,heimat"),
        "fitx" to gyms("FITX", "fitx.api.magicline.com", "fitx"),
    )

    private fun gyms(breaker: String, host: String, names: String) = mapOf(
        "breaker" to breaker, "hosts" to host, "boxes" to EUROPE, "names" to names, "timeoutMs" to "10000",
        "urlList" to "https://$host/connect/v1/studio", "markList" to "\"studioName\"", "rows" to "^", "id" to "id", "name" to "studioName", "zone" to "zoneId",
        "lat" to "address.latitude", "lng" to "address.longitude", "address" to "address.street+address.houseNumber", "phone" to "studioPhone",
        "url" to "https://$host/connect/v1/studio/{ID}/utilization", "mark" to "\"isCurrent\"", "none" to "is disabled for this studio",
        "hours" to "items", "from" to "startTime", "current" to "isCurrent", "fill" to "percentage", "word" to "level",
        "words" to "LOW=0-48,NORMAL=30-85,HIGH=70-100",
    )

    /** `grades` = our grade = the source's name(s) for it; without `fuel` the names are fields of the station, with `price`, `time` and `ok` after them. */
    private val FUEL = mapOf(
        "fuelit" to mapOf(
            "breaker" to "FUELIT", "label" to "Osservaprezzi carburanti", "hosts" to "carburanti.mise.gov.it", "boxes" to "35.4,6.6,47.1,18.6",
            "url" to "https://carburanti.mise.gov.it/ospzApi/search/zone#{\"points\":[{\"lat\":{LAT},\"lng\":{LNG}}],\"radius\":3}", "mark" to "\"success\":true", "rows" to "\"results\"",
            "lat" to "location.lat", "lng" to "location.lng", "name" to "name", "brand" to "brand", "address" to "address", "time" to "insertDate",
            "list" to "fuels", "fuel" to "name", "price" to "price", "grades" to "Regular=Benzina,Diesel=Gasolio", "currency" to "EUR", "days" to "10",
        ),
        "fuelfr" to mapOf(
            "breaker" to "FUELFR", "label" to "prix-carburants.gouv.fr", "hosts" to "data.economie.gouv.fr", "boxes" to "41.3,-5.2,51.2,9.7",
            "url" to "https://data.economie.gouv.fr/api/explore/v2.1/catalog/datasets/prix-des-carburants-en-france-flux-instantane-v2/records?limit=100&where=within_distance(geom,geom%27POINT({LNG}%20{LAT})%27,3km)",
            "mark" to "\"results\"", "rows" to "\"results\"", "lat" to "geom.lat", "lng" to "geom.lon", "address" to "adresse", "city" to "ville",
            "grades" to "Regular=sp95,E10=e10,Premium=sp98,Diesel=gazole", "price" to "_prix", "time" to "_maj", "zone" to "Europe/Paris", "clock" to "local",
            "echo" to "prix", // every price a second time, as text: a price that is not in it as well is not taken
            "currency" to "EUR", "days" to "10",
        ),
        "fuelat" to mapOf(
            "breaker" to "FUELAT", "label" to "E-Control", "hosts" to "api.e-control.at", "boxes" to "46.3,9.5,49.1,17.2", "digits" to "4", // answers with the ten nearest
            "url" to "https://api.e-control.at/sprit/1.0/search/gas-stations/by-address?latitude={LAT}&longitude={LNG}&fuelType=SUP&includeClosed=true",
            "url2" to "https://api.e-control.at/sprit/1.0/search/gas-stations/by-address?latitude={LAT}&longitude={LNG}&fuelType=DIE&includeClosed=true",
            "mark" to "^[", "rows" to "^", "lat" to "location.latitude", "lng" to "location.longitude", "name" to "name", "brand" to "name", "address" to "location.address", "city" to "location.city",
            "list" to "prices", "fuel" to "fuelType", "price" to "amount", "grades" to "Regular=SUP,Diesel=DIE", "currency" to "EUR",
        ),
        "fuelhr" to mapOf(
            "breaker" to "FUELHR", "label" to "mzoe-gor.hr", "hosts" to "mzoe-gor.hr", "boxes" to "42.3,13.4,46.6,19.5", "timeoutMs" to "20000", "keepMin" to "720",
            "url" to "https://mzoe-gor.hr/data.json", "mark" to "\"postajas\"", "rows" to "\"postajas\"",
            "lat" to "long", "lng" to "lat", // their own mix-up; put right one day, every station falls outside the box and nothing is shown
            "name" to "naziv", "brand" to "obveznik_id", "brandTable" to "\"obvezniks\";id;naziv", "address" to "adresa", "city" to "mjesto",
            "list" to "cjenici", "fuel" to "gorivo_id", "fuelTable" to "\"gorivos\";id;vrsta_goriva_id", "price" to "cijena", "grades" to "Regular=2;1,Premium=6;5,Diesel=8;7", "currency" to "EUR",
        ),
        "fuelsi" to mapOf(
            "breaker" to "FUELSI", "label" to "goriva.si", "hosts" to "goriva.si", "boxes" to "45.4,13.3,46.9,16.7",
            "url" to "https://goriva.si/api/v1/search/?position={LAT},{LNG}&radius=5000&format=json", "mark" to "\"results\"", "rows" to "\"results\"", "lat" to "lat", "lng" to "lng",
            "name" to "name", "address" to "address", "grades" to "Regular=prices.95,Premium=prices.100;prices.98,Diesel=prices.dizel", "currency" to "EUR",
        ),
        "fuelcl" to mapOf(
            "breaker" to "FUELCL", "label" to "Bencina en Línea", "hosts" to "api.bencinaenlinea.cl", "boxes" to "-56,-76,-17.4,-66.3", "timeoutMs" to "20000", "keepMin" to "1440",
            "url" to "https://api.bencinaenlinea.cl/api/busqueda_estacion_filtro", "mark" to "\"data\"", "rows" to "\"data\"", "lat" to "latitud", "lng" to "longitud", "address" to "direccion", "city" to "comuna",
            "list" to "combustibles", "fuel" to "nombre_corto", "price" to "precio", "time" to "precio_fecha", "zone" to "America/Santiago",
            "grades" to "Regular=93;A93,Midgrade=95;A95,Premium=97;A97,Diesel=DI;ADI", "currency" to "CLP", "days" to "35",
        ),
        "fueldk" to mapOf(
            "breaker" to "FUELDK", "label" to "OK", "hosts" to "mobility-prices.ok.dk", "boxes" to "54.5,8.0,57.8,15.3", "keepMin" to "180", "brandName" to "OK",
            "url" to "https://mobility-prices.ok.dk/api/v1/fuel-prices", "mark" to "\"items\"", "rows" to "\"items\"", "lat" to "coordinates.latitude", "lng" to "coordinates.longitude",
            "address" to "street+house_number", "city" to "city", "time" to "last_updated_time", "list" to "prices", "fuel" to "product_name", "price" to "price",
            "grades" to "Regular=Blyfri 95,Premium=Oktan 100,Diesel=Svovlfri Diesel", "currency" to "DKK", "days" to "10",
        ),
        "fuelwa" to mapOf(
            "breaker" to "FUELWA", "label" to "FuelWatch", "hosts" to "www.fuelwatch.wa.gov.au", "boxes" to "-35.3,112.8,-13.6,129.1", "keepMin" to "180",
            "url" to "https://www.fuelwatch.wa.gov.au/api/sites?fuelType=ULP", "url2" to "https://www.fuelwatch.wa.gov.au/api/sites?fuelType=DSL", "mark" to "\"siteName\"", "rows" to "^",
            "lat" to "address.latitude", "lng" to "address.longitude", "name" to "siteName", "address" to "address.line1", "city" to "address.location",
            "fuel" to "product.shortName", "price" to "product.priceToday", "grades" to "Regular=ULP,Diesel=DSL", "scale" to "0.01", "currency" to "AUD",
        ),
        "petrolspy" to petrolSpy("AUD", "-44,112.5,-10,154"),
        "petrolspynz" to petrolSpy("NZD", "-48,166,-34,179"),
        // Two XML files: places and prices by the place's number, without a date. Asked last, and GasBuddy covers Mexico as well.
        "fuelmx" to mapOf(
            "breaker" to "FUELMX", "label" to "CNE", "hosts" to "publicacionexterna.azurewebsites.net", "boxes" to "14.5,-118.5,32.8,-86.6", "timeoutMs" to "20000", "keepMin" to "1440",
            "urlList" to "https://publicacionexterna.azurewebsites.net/publicaciones/places", "url" to "https://publicacionexterna.azurewebsites.net/publicaciones/prices", "mark" to "<places>",
            "grades" to "Regular=regular,Premium=premium,Diesel=diesel", "currency" to "MXN",
        ),
    )

    private fun petrolSpy(currency: String, boxes: String) = mapOf(
        "breaker" to "PETROLSPY", "switch" to "petrolspy", "label" to "PetrolSpy", "hosts" to "petrolspy.com.au", "boxes" to boxes,
        "url" to "https://petrolspy.com.au/webservice-1/station/box?neLat={N}&neLng={E}&swLat={S}&swLng={W}", "mark" to "\"list\":", "rows" to "\"list\":",
        "lat" to "location.y", "lng" to "location.x", "name" to "name", "brand" to "brand", "address" to "address", "city" to "suburb",
        "grades" to "Regular=prices.U91,E10=prices.E10,Midgrade=prices.U95,Premium=prices.U98,Diesel=prices.DIESEL;prices.PremDSL",
        "price" to ".amount", "time" to ".updated", "ok" to ".relevant", "scale" to "0.01", "currency" to currency, "days" to "10",
    )

    /** `free`, `total`, `time` and `ok` come from the live row; with a second list (`urlList`) the rest comes from the row there with the same id. */
    private val PARKING = mapOf(
        "parkwhiz" to mapOf(
            "breaker" to "PARKWHIZ", "label" to "ParkWhiz", "hosts" to "api.parkwhiz.com", "boxes" to AMERICA, "digits" to "3", "booking" to "1",
            "url" to "https://api.parkwhiz.com/v4/quotes/?q=coordinates:{LAT},{LNG}%20distance:0.5&start_time={FROM}&end_time={TO}", "mark" to "^[", "rows" to "^",
            "name" to "_embedded.pw:location.name", "lat" to "_embedded.pw:location.entrances.0.coordinates.0", "lng" to "_embedded.pw:location.entrances.0.coordinates.1",
            "address" to "_embedded.pw:location.address1", "country" to "_embedded.pw:location.country", "currencyAt" to "_embedded.pw:location.currency",
            "price" to "purchase_options.0.price.{CUR}", "ok" to "purchase_options.0.space_availability.status!=unavailable",
        ),
        "spothero" to mapOf(
            "breaker" to "SPOTHERO", "label" to "SpotHero", "hosts" to "api.spothero.com", "boxes" to AMERICA, "digits" to "3", "booking" to "1",
            "url" to "https://api.spothero.com/v2/search/transient?lat={LAT}&lon={LNG}&starts={FROM}&ends={TO}", "mark" to "\"results\"", "rows" to "\"results\"",
            "name" to "facility.common.title", "lat" to "facility.common.addresses.0.latitude", "lng" to "facility.common.addresses.0.longitude",
            "address" to "facility.common.addresses.0.street_address", "country" to "facility.common.addresses.0.country", "currencyAt" to "rates.0.quote.total_price.currency_code",
            "price" to "rates.0.quote.total_price.value", "scale" to "0.01", "ok" to "availability.available=true",
        ),
        "parkparis" to city("PARKPARIS", "Ville de Paris", "opendata.paris.fr", "48.81,2.22,48.91,2.42", "stationnement-en-ouvrage", // prices only
            "&where=ylat%3E{S}%20and%20ylat%3C{N}%20and%20xlong%3E{W}%20and%20xlong%3C{E}",
            "name" to "nom", "lat" to "ylat", "lng" to "xlong", "address" to "adresse", "total" to "nb_places", "price" to "tarif_1h", "currency" to "EUR", "ok" to "type_usagers=tous",
            "keepMin" to "10080", "reach" to "0.02"),
        "parkgent" to city("PARKGENT", "Stad Gent", "data.stad.gent", "50.98,3.6,51.15,3.85", "bezetting-parkeergarages-real-time", "",
            "name" to "name", "lat" to "location.lat", "lng" to "location.lon", "free" to "availablecapacity", "total" to "totalcapacity", "time" to "lastupdate", "ok" to "isopennow=1;temporaryclosed=0"),
        "parkbasel" to city("PARKBASEL", "Kanton Basel-Stadt", "data.bs.ch", "47.5,7.5,47.62,7.7", "100088", "",
            "name" to "title", "lat" to "geo_point_2d.lat", "lng" to "geo_point_2d.lon", "address" to "address", "free" to "free", "total" to "total", "time" to "published", "ok" to "status=offen"),
        "parkbologna" to city("PARKBOLOGNA", "Comune di Bologna", "opendata.comune.bologna.it", "44.42,11.2,44.56,11.45", "disponibilita-parcheggi-vigente", "",
            "name" to "parcheggio", "lat" to "coordinate.lat", "lng" to "coordinate.lon", "free" to "posti_liberi", "total" to "posti_totali", "time" to "data", "zone" to "Europe/Rome", "clock" to "local"),
        "parknantes" to city("PARKNANTES", "Nantes Métropole", "data.nantesmetropole.fr", "47.15,-1.65,47.28,-1.45", "244400404_parkings-publics-nantes-disponibilites", "",
            "name" to "grp_nom", "lat" to "location.lat", "lng" to "location.lon", "address" to "adresse", "free" to "grp_disponible", "total" to "grp_exploitation", "time" to "grp_horodatage", "ok" to "grp_statut=5"),
        "parkstrasbourg" to city("PARKSTRASBOURG", "Strasbourg", "data.strasbourg.eu", "48.5,7.6,48.65,7.85", "occupation-parkings-temps-reel", "",
            "name" to "nom_parking", "lat" to "position.lat", "lng" to "position.lon", "free" to "libre", "total" to "total", "time" to "ts", "zone" to "Europe/Paris", "clock" to "local", "ok" to "etat=1"),
    )

    /** One city on the open data portal software that most of them share. */
    private fun city(breaker: String, label: String, host: String, boxes: String, set: String, where: String, vararg more: Pair<String, String>) = mapOf(
        "breaker" to breaker, "label" to label, "hosts" to host, "boxes" to boxes, "mark" to "\"results\"", "rows" to "\"results\"",
        "url" to "https://$host/api/explore/v2.1/catalog/datasets/$set/records?limit=100$where", *more,
    )

    val FUEL_KEYS: List<String> = FUEL.keys.toList()
    val PARKING_KEYS: List<String> = PARKING.keys.toList()
    val ALL: Map<String, Map<String, String>> = BUSY + FUEL + PARKING + RegisterDefaults.ALL
}
