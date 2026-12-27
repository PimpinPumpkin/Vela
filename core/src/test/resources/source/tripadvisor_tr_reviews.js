if (window.taValidate == undefined) {
   window.taOnLoad   = window.onload;
   window.taValList  = Array();
   window.ta
holderElement.innerHTML = '<div id="CDSWIDSSP" class="widSSP widSSP" style="width: 468px;"> '+
'<a class="widSSPClickWrap" target=\'_blank\' href=\'https://www.tripadvisor.com/Attraction_Review-g293974-d294497-Reviews-Hagia_Sophia_Grand_Mosque-Istanbul.html\' onclick=\'ta.cds.handleTALink(11900,this);return true;\'></a> '+
'<div class="widSSPData  withBorder   cx_brand_refresh "> '+
'<div class="widSSPBranding"> '+
'<dl> '+
'<dt> '+
'<a target="_blank" href="https://www.tripadvisor.com/"><img src="https://www.tripadvisor.com/img/cdsi/img2/branding/v2/Tripadvisor_lockup_horizontal_secondary_registered-11900-2.svg" alt="TripAdvisor" class="logo"/></a> '+
'</dt> '+
'</dl> '+
'</div><!--/ cdsBranding--> '+
'<div class="widSSPComponent"> '+
'<div class="widSSPSummary"> '+
'<dl> '+
'<a target=\'_blank\' href=\'https://www.tripadvisor.com/Attraction_Review-g293974-d294497-Reviews-Hagia_Sophia_Grand_Mosque-Istanbul.html\' onclick=\'ta.cds.handleTALink(11900,this);return true;\'> '+
'<dt class="widSSPH18">Hagia Sophia Grand Mosque</dt> '+
'</a> '+
'</dl> '+
'</div><!--/ cdsSummary--> '+
'</div><!--/ cdsComponent--> '+
'<div class="widSSPWrap widSSPOptional"> '+
'<div class="widSSPInformation"> '+
'<div class="widSSPWrap"> '+
'<dl> '+
'<dt class="widSSPH11">Tripadvisor Ranking</dt> </dl> '+
'<div class="widSSPPopIdx widSSPSingle"> '+
'<span class="widSSPPopIdxData"> '+
'<span class="widSSPPopIdxData"> '+
'<sup>#</sup>88 of 1905 '+
'</span> '+
'things to do in Istanbul '+
'</span> '+
'</div><!--/ popIdx--> '+
'</div><!--/ cdsWrap--> '+
'</div><!--/ cdsInformation--> '+
'</div><!--/ cdsWrap--> '+
'<div class="widSSPComponent widSSPOptional"> '+
'<dl class="widSSPReviews"> '+
'<dt class="widSSPH11">Recent Traveler Reviews</dt> '+
'<dd class="widSSPOneReview"> '+
'<ul class="widSSPBullet"> '+
'<li> '+
'<span class="widSSPQuote">&#x201c;Don\'t go. No longer a must-see (as of Dec 2026). Not our first visit to Hagia...&#x201d;</span> '+
'<span><a href="https://www.tripadvisor.com/ShowUserReviews-g293974-d294497-r1089252495-Hagia_Sophia_Grand_Mosque-Istanbul.html" onclick="ta.cds.handleTALink(11900,this);window.open(this.href, \'newTAWindow\', \'toolbar=1,resizable=1,menubar=1,location=1,status=1,scrollbars=1,width=800,height=600\'); return false">more</a></span> '+
'</li> '+
'<li> '+
'<span class="widSSPQuote">&#x201c;I haven\'t been very satisfied with the hospitality of this place.&#x201d;</span> '+
'<span><a href="https://www.tripadvisor.com/ShowUserReviews-g293974-d294497-r1089212918-Hagia_Sophia_Grand_Mosque-Istanbul.html" onclick="ta.cds.handleTALink(11900,this);window.open(this.href, \'newTAWindow\', \'toolbar=1,resizable=1,menubar=1,location=1,status=1,scrollbars=1,width=800,height=600\'); return false">more</a></span> '+
'</li> '+
'<li> '+
'<span class="widSSPQuote">&#x201c;Hagia Sophia history & experience museum '+
'Admission fee 2,900 TL but not worth the money, absolutely...&#x201d;</span> '+
'<span><a href="https://www.tripadvisor.com/ShowUserReviews-g293974-d294497-r1089058193-Hagia_Sophia_Grand_Mosque-Istanbul.html" onclick="ta.cds.handleTALink(11900,this);window.open(this.href, \'newTAWindow\', \'toolbar=1,resizable=1,menubar=1,location=1,status=1,scrollbars=1,width=800,height=600\'); return false">more</a></span> '+
'</li> '+
'<li> '+
'<span class="widSSPQuote">&#x201c;We loved it in Turkey, we recommend there million times&#x201d;</span> '+
'<span><a href="https://www.tripadvisor.com/ShowUserReviews-g293974-d294497-r1088778571-Hagia_Sophia_Grand_Mosque-Istanbul.html" onclick="ta.cds.handleTALink(11900,this);window.open(this.href, \'newTAWindow\', \'toolbar=1,resizable=1,menubar=1,location=1,status=1,scrollbars=1,width=800,height=600\'); return false">more</a></span> '+
'</li> '+
'</ul><!--/ bullet--> '+
'</dd><!--/ hReview--> '+
'</dl> '+
'</div> '+
'<div class="widSSPAll"> '+
'<ul class="widSSPReadReview"> '+
'<li><a href="https://www.tripadvisor.com/Attraction_Review-g293974-d294497-Reviews-Hagia_Sophia_Grand_Mosque-Istanbul.html" id="allreviews" onclick="ta.cds.handleTALink(11900,this);window.open(this.href, \'newTAWindow\', \'toolbar=1,resizable=1,menubar=1,location=1,status=1,scrollbars=1,width=800,height=600\'); return false">Read reviews</a></li> '+
'</ul> '+
'<ul class="widSSPWriteReview"> '+
'<li><a href="https://www.tripadvisor.com/UserReview-g293974-d294497-Hagia_Sophia_Grand_Mosque-Istanbul.html" id="writereview" onclick="ta.cds.handleTALink(11900,this);window.open(this.href, \'newTAWindow\', \'toolbar=1,resizable=1,menubar=1,location=1,status=1,scrollbars=1,width=800,height=600\'); return false">Write a review</a></li> </ul> '+
'</div><!--/ cdsAll--> '+
'</div><!--/ cdsData--> '+
'</div><!--/ CDSPOP.cdsBx--> '+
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
            links[i].setAttribute('rel', 'nofollow');
          }
        }
      }
      else {
        if (links[i].text) {
          var key = links[i].text.trim();
          if (! (key in linkStatus) || linkStatus[key]) {
            links[i].setAttribute('rel', 'nofollow');
          }
        }
      }
    }

    widgetHtml = holderElement.innerHTML;
  }
  else {
    var widgetHtml = '<div id="CDSWIDSSP" class="widSSP widSSP" style="width: 468px;"> '+
'<a class="widSSPClickWrap" target=\'_blank\' href=\'https://www.tripadvisor.com/Attraction_Review-g293974-d294497-Reviews-Hagia_Sophia_Grand_Mosque-Istanbul.html\' onclick=\'ta.cds.handleTALink(11900,this);return true;\'></a> '+
'<div class="widSSPData  withBorder   cx_brand_refresh "> '+
'<div class="widSSPBranding"> '+
'<dl> '+
'<dt> '+
'<a target="_blank" href="https://www.tripadvisor.com/"><img src="https://www.tripadvisor.com/img/cdsi/img2/branding/v2/Tripadvisor_lockup_horizontal_secondary_registered-11900-2.svg" alt="TripAdvisor" class="logo"/></a> '+
'</dt> '+
'</dl> '+
'</div><!--/ cdsBranding--> '+
'<div class="widSSPComponent"> '+
'<div class="widSSPSummary"> '+
'<dl> '+
'<a target=\'_blank\' href=\'https://www.tripadvisor.com/Attraction_Review-g293974-d294497-Reviews-Hagia_Sophia_Grand_Mosque-Istanbul.html\' onclick=\'ta.cds.handleTALink(11900,this);return true;\'> '+
'<dt class="widSSPH18">Hagia Sophia Grand Mosque</dt> '+
'</a> '+
'</dl> '+
'</div><!--/ cdsSummary--> '+
'</div><!--/ cdsComponent--> '+
'<div class="widSSPWrap widSSPOptional"> '+
'<div class="widSSPInformation"> '+
'<div class="widSSPWrap"> '+
'<dl> '+
'<dt class="widSSPH11">Tripadvisor Ranking</dt> </dl> '+
'<div class="widSSPPopIdx widSSPSingle"> '+
'<span class="widSSPPopIdxData"> '+
'<span class="widSSPPopIdxData"> '+
'<sup>#</sup>88 of 1905 '+
'</span> '+
'things to do in Istanbul '+
'</span> '+
'</div><!--/ popIdx--> '+
'</div><!--/ cdsWrap--> '+
'</div><!--/ cdsInformation--> '+
'</div><!--/ cdsWrap--> '+
'<div class="widSSPComponent widSSPOptional"> '+
'<dl class="widSSPReviews"> '+
'<dt class="widSSPH11">Recent Traveler Reviews</dt> '+
'<dd class="widSSPOneReview"> '+
'<ul class="widSSPBullet"> '+
'<li> '+
'<span class="widSSPQuote">&#x201c;Don\'t go. No longer a must-see (as of Dec 2026). Not our first visit to Hagia...&#x201d;</span> '+
'<span><a href="https://www.tripadvisor.com/ShowUserReviews-g293974-d294497-r1089252495-Hagia_Sophia_Grand_Mosque-Istanbul.html" onclick="ta.cds.handleTALink(11900,this);window.open(this.href, \'newTAWindow\', \'toolbar=1,resizable=1,menubar=1,location=1,status=1,scrollbars=1,width=800,height=600\'); return false">more</a></span> '+
'</li> '+
'<li> '+
'<span class="widSSPQuote">&#x201c;I haven\'t been very satisfied with the hospitality of this place.&#x201d;</span> '+
'<span><a href="https://www.tripadvisor.com/ShowUserReviews-g293974-d294497-r1089212918-Hagia_Sophia_Grand_Mosque-Istanbul.html" onclick="ta.cds.handleTALink(11900,this);window.open(this.href, \'newTAWindow\', \'toolbar=1,resizable=1,menubar=1,location=