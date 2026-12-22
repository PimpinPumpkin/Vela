if (window.taValidate == undefined) {
   window.taOnLoad   = window.onload;
   window.taValList  = Array();
   window.ta
holderElement.innerHTML = '<div id="CDSWIDSSP" class="widSSP widSSP" style="width: 468px;"> '+
'<a class="widSSPClickWrap" target=\'_blank\' href=\'https://www.tripadvisor.com/Attraction_Review-g295424-d1210327-Reviews-The_Dubai_Mall-Dubai_Emirate_of_Dubai.html\' onclick=\'ta.cds.handleTALink(11900,this);return true;\'></a> '+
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
'<a target=\'_blank\' href=\'https://www.tripadvisor.com/Attraction_Review-g295424-d1210327-Reviews-The_Dubai_Mall-Dubai_Emirate_of_Dubai.html\' onclick=\'ta.cds.handleTALink(11900,this);return true;\'> '+
'<dt class="widSSPH18">The Dubai Mall</dt> '+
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
'<sup>#</sup>3 of 775 '+
'</span> '+
'things to do in Dubai '+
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
'<span class="widSSPQuote">&#x201c;An impressive shopping mall with so much more than just shops. The architecture, Dubai Aquarium and...&#x201d;</span> '+
'<span><a href="https://www.tripadvisor.com/ShowUserReviews-g295424-d1210327-r1089174455-The_Dubai_Mall-Dubai_Emirate_of_Dubai.html" onclick="ta.cds.handleTALink(11900,this);window.open(this.href, \'newTAWindow\', \'toolbar=1,resizable=1,menubar=1,location=1,status=1,scrollbars=1,width=800,height=600\'); return false">more</a></span> '+
'</li> '+
'<li> '+
'<span class="widSSPQuote">&#x201c;The mall is huge, modern, and full of energy, with endless shops, great food options, and...&#x201d;</span> '+
'<span><a href="https://www.tripadvisor.com/ShowUserReviews-g295424-d1210327-r1088963826-The_Dubai_Mall-Dubai_Emirate_of_Dubai.html" onclick="ta.cds.handleTALink(11900,this);window.open(this.href, \'newTAWindow\', \'toolbar=1,resizable=1,menubar=1,location=1,status=1,scrollbars=1,width=800,height=600\'); return false">more</a></span> '+
'</li> '+
'<li> '+
'<span class="widSSPQuote">&#x201c;amazing mall , all clean, and a lot of shops&#x201d;</span> '+
'<span><a href="https://www.tripadvisor.com/ShowUserReviews-g295424-d1210327-r1088889685-The_Dubai_Mall-Dubai_Emirate_of_Dubai.html" onclick="ta.cds.handleTALink(11900,this);window.open(this.href, \'newTAWindow\', \'toolbar=1,resizable=1,menubar=1,location=1,status=1,scrollbars=1,width=800,height=600\'); return false">more</a></span> '+
'</li> '+
'<li> '+
'<span class="widSSPQuote">&#x201c;The biggest mall.We bought everything we wanted.&#x201d;</span> '+
'<span><a href="https://www.tripadvisor.com/ShowUserReviews-g295424-d1210327-r1088457228-The_Dubai_Mall-Dubai_Emirate_of_Dubai.html" onclick="ta.cds.handleTALink(11900,this);window.open(this.href, \'newTAWindow\', \'toolbar=1,resizable=1,menubar=1,location=1,status=1,scrollbars=1,width=800,height=600\'); return false">more</a></span> '+
'</li> '+
'</ul><!--/ bullet--> '+
'</dd><!--/ hReview--> '+
'</dl> '+
'</div> '+
'<div class="widSSPAll"> '+
'<ul class="widSSPReadReview"> '+
'<li><a href="https://www.tripadvisor.com/Attraction_Review-g295424-d1210327-Reviews-The_Dubai_Mall-Dubai_Emirate_of_Dubai.html" id="allreviews" onclick="ta.cds.handleTALink(11900,this);window.open(this.href, \'newTAWindow\', \'toolbar=1,resizable=1,menubar=1,location=1,status=1,scrollbars=1,width=800,height=600\'); return false">Read reviews</a></li> '+
'</ul> '+
'<ul class="widSSPWriteReview"> '+
'<li><a href="https://www.tripadvisor.com/UserReview-g295424-d1210327-The_Dubai_Mall-Dubai_Emirate_of_Dubai.html" id="writereview" onclick="ta.cds.handleTALink(11900,this);window.open(this.href, \'newTAWindow\', \'toolbar=1,resizable=1,menubar=1,location=1,status=1,scrollbars=1,width=800,height=600\'); return false">Write a review</a></li> </ul> '+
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
'<a class="widSSPClickWrap" target=\'_blank\' href=\'https://www.tripadvisor.com/Attraction_Review-g295424-d1210327-Reviews-The_Dubai_Mall-Dubai_Emirate_of_Dubai.html\' onclick=\'ta.cds.handleTALink(11900,this);return true;\'></a> '+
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
'<a target=\'_blank\' href=\'https://www.tripadvisor.com/Attraction_Review-g295424-d1210327-Reviews-The_Dubai_Mall-Dubai_Emirate_of_Dubai.html\' onclick=\'ta.cds.handleTALink(11900,this);return true;\'> '+
'<dt class="widSSPH18">The Dubai Mall</dt> '+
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
'<sup>#</sup>3 of 775 '+
'</span> '+
'things to do in Dubai '+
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
'<span class="widSSPQuote">&#x201c;An impressive shopping mall with so much more than just shops. The architecture, Dubai Aquarium and...&#x201d;</span> '+
'<span><a href="https://www.tripadvisor.com/ShowUserReviews-g295424-d1210327-r1089174455-The_Dubai_Mall-Dubai_Emirate_of_Dubai.html" onclick="ta.cds.handleTALink(11900,this);window.open(this.href, \'newTAWindow\', \'toolbar=1,resizable=1,menubar=1,location=1,status=1,scrollbars=1,width=800,height=600\'); return false">more</a></span> '+
'</li> '+
'<li> '+
'<span class="widSSPQuote">&#x201c;The mall is huge, modern, and full of energy, with endless shops, great food options, and...&#x201d;</span> '+
'<span><a href="https://www.tripadvisor.com/ShowUserReviews-g295424-d1210327-r1088963826-The_Dubai_Mall-Dubai_Emirate_of_Dubai.html" onclick="ta.cds.handleTALink(11900,this);window.open(this.href, \'newTAWindow\', \'