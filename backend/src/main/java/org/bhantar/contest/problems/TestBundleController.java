package org.bhantar.contest.problems;

import java.util.Map;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/admin/test-bundles")
@PreAuthorize("hasRole('SUPER_ADMIN')")
public class TestBundleController {
    private final TestBundleService bundles;

    public TestBundleController(TestBundleService bundles) {
        this.bundles = bundles;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String,Object> upload(@Valid @RequestBody TestBundleService.Upload request) throws Exception {
        return bundles.upload(request, null);
    }

    @PostMapping(path="/zip", consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String,Object> uploadZip(@RequestPart("file") MultipartFile file) throws Exception {
        return bundles.uploadZip(file, null);
    }
}
