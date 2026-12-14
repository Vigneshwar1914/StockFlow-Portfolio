package com.stockflow.reporting;

import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.UUID;

@RestController
@RequestMapping("/api")
class ReportingController {
    private final ReportingService service;
    ReportingController(ReportingService service){this.service=service;}

    @GetMapping("/dashboard")
    ReportingService.Dashboard dashboard(@AuthenticationPrincipal Jwt p,@RequestParam(required=false) UUID warehouseId){return service.dashboard(p,warehouseId);}

    @GetMapping("/alerts")
    ReportingService.AlertPage alerts(@AuthenticationPrincipal Jwt p,@RequestParam(required=false) UUID warehouseId,@RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="25") int size){return service.alerts(p,warehouseId,page,size);}

    @GetMapping("/reports/{name}")
    ReportingService.ReportPage report(@AuthenticationPrincipal Jwt p,@PathVariable String name,@RequestParam(required=false) UUID warehouseId,@RequestParam(required=false) UUID productId,@RequestParam(required=false) LocalDate from,@RequestParam(required=false) LocalDate to,@RequestParam(required=false) String status,@RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="25") int size){return service.report(p,name,new ReportingService.Filter(warehouseId,productId,from,to,status),page,size);}

    @GetMapping("/reports/{name}/export")
    ResponseEntity<ByteArrayResource> export(@AuthenticationPrincipal Jwt p,@PathVariable String name,@RequestParam String format,@RequestParam(required=false) UUID warehouseId,@RequestParam(required=false) UUID productId,@RequestParam(required=false) LocalDate from,@RequestParam(required=false) LocalDate to,@RequestParam(required=false) String status){var file=service.export(p,name,new ReportingService.Filter(warehouseId,productId,from,to,status),format);return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.parseMediaType(file.contentType())).header(HttpHeaders.CONTENT_DISPOSITION,"attachment; filename=\""+file.filename()+"\"").contentLength(file.bytes().length).body(new ByteArrayResource(file.bytes()));}

    @GetMapping("/audit")
    ReportingService.AuditPage audit(@AuthenticationPrincipal Jwt p,@RequestParam(required=false) String action,@RequestParam(required=false) String resourceType,@RequestParam(required=false) UUID actorId,@RequestParam(required=false) LocalDate from,@RequestParam(required=false) LocalDate to,@RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="25") int size){return service.audit(p,action,resourceType,actorId,from,to,page,size);}
}
