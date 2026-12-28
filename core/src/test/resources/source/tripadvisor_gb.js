if (window.taValidate == undefined) {
   window.taOnLoad   = window.onload;
   window.taValList  = Array();
   window.ta
holderElement.innerHTML = '<div id="CDSRATINGWIDGET2" class="cdsROW white   border   narrow   cx_brand_refresh "> '+
'<div id="CDSROWCONTAINER2" class="cdsROWContainer"> '+
'<div id="CDSROWLOC2" class="cdsComponent cdsLocName"> '+
'<a href="http://www.tripadvisor.com/Attraction_Review-g186338-d187555-Reviews-The_British_Museum-London_England.html" target="_blank" onclick="ta.cds.handleTALink(18034, this); return true;"> '+
'The British Museum '+
'</a> '+
'</div> '+
'<div id="CDSROWRATING2" class="cdsComponent cdsRating"> '+
'<span class="ui_bubble_rating bubble_46"></span> '+
'<br/> '+
'<span> '+
'75,310 reviews </span> '+
'</div> '+
'<div id="CDSROWLOGO2" class="cdsComponent logo"> '+
'<a target="_blank" href="https://www.tripadvisor.com/"><img src="https://www.tripadvisor.com/img/cdsi/img2/branding/v2/Tripadvisor_lockup_horizontal_secondary_registered-18034-2.svg" alt="Tripadvisor"/></a> '+
'</div> '+
'</div> '+
'</div> '+
'<img style="display:none;" src="https://www.tripadvisor.com/img/cdsi/img2/branding/v2/Tripadvisor_lockup_horizontal_secondary_registered-18034-2.svg" onload="resizeRatingsOnlyWidget({ '+
'    wide: false, '+
'    widgetDivId: \'CDSRATINGWIDGET2\', '+
'    locDivId: \'CDSROWLOC2\', '+
'    maxLocFontSize: 14, '+
'    minLocFontSize: 12, '+
'    maxHeight: 39 '+
'    });;this.parentNode.removeChild(this);"></img> '+
'';

  var links = holderElement.getElementsByTagName('a');
  if (links) {
    for (var i = 0; i < links.length; i++) {

      // Special case for homepage link. The function returns true if we find a homepage link. In that case, we don't
      // to apply other rules.
      if(checkHomePageLink(links[i], isHomePageLinkNoFollow)) {
        continue;
      }

      // Check if it's an image link
      var images = links[i].getElementsByTagName("img");
      if (images && images.length > 0) {
        // If the image has alt attribute
        if (images[0].getAttribute('alt')) {
          var key = images[0].getAttribute('alt').trim();
          if (! (key in imageStatus) || imageStatus[key]) {
            links[i].setAttribute('rel', 'nofollow');
          }
        }
        // No alt attribute case. The no follow status for those are stored under "". If no alt attribute links in
        // embed code don't exist, we should nofollow any no alt attribute links in the rendered code. Unless it's a
        // homepage but we handled that above. I haven't seen any no alt non-homepage image link in the rendered code
        // so this is just a safeguard
        else {
          if(! ("" in imageStatus) || imageStatus[""]) {
    