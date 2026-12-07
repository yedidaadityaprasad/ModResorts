package com.acme.modres.mbean;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.logging.Logger;

import com.acme.modres.mbean.reservation.ReservationList;
import com.google.gson.Gson;

import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.core.sync.RequestBody;

/**
 * Utility class for reading configuration files.
 *
 * Cloud-native migration (cr-java-0062):
 *   Replaced local file write operations (FileOutputStream to a temp file at line 24)
 *   with Amazon S3 object storage for durable, cloud-compatible configuration access.
 *
 *   Strategy:
 *     1. On first access, the classpath resource is uploaded to S3 (bootstrap / seed).
 *     2. Subsequent reads fetch the object directly from S3 as an InputStream,
 *        eliminating all writes to the ephemeral local file system.
 *
 *   Environment variables required:
 *     S3_BUCKET_NAME  - the S3 bucket used to store configuration objects
 */
public final class IOUtils {

  private static final Logger logger = Logger.getLogger(IOUtils.class.getName());

  /**
   * Reads a configuration resource from Amazon S3.
   * If the object does not yet exist in S3, it is seeded from the classpath resource
   * and then read back — ensuring the first deployment works without manual S3 setup.
   *
   * Replaces the previous implementation that wrote the classpath resource to a local
   * temp file via {@code FileOutputStream} (original line 24), which is incompatible
   * with ephemeral cloud / container file systems.
   *
   * @param path  the resource name (e.g. "ops.json", "reservations.json")
   * @return an open {@link InputStream} positioned at the start of the S3 object,
   *         or {@code null} if the resource cannot be found or an error occurs
   */
  public static InputStream getInputStreamFromS3(String path) {
    String s3BucketName = System.getenv("S3_BUCKET_NAME");
    S3Client s3Client = S3Client.builder().build();

    try {
      // Attempt to fetch the object directly from S3
      GetObjectRequest getRequest = GetObjectRequest.builder()
          .bucket(s3BucketName)
          .key(path)
          .build();

      try {
        ResponseInputStream<GetObjectResponse> s3Object = s3Client.getObject(getRequest);
        logger.info("Reading configuration from S3: s3://" + s3BucketName + "/" + path);
        return s3Object;
      } catch (NoSuchKeyException e) {
        // Object not yet in S3 — seed it from the classpath resource
        logger.info("Config object not found in S3; seeding from classpath: " + path);
        InputStream classpathStream = IOUtils.class.getClassLoader().getResourceAsStream(path);
        if (classpathStream == null) {
          logger.severe("Classpath resource not found: " + path);
          return null;
        }

        byte[] buffer = readAllBytes(classpathStream);
        classpathStream.close();

        // Upload classpath resource to S3 for durable storage
        // (replaces FileOutputStream write to local temp file at original line 24)
        PutObjectRequest putRequest = PutObjectRequest.builder()
            .bucket(s3BucketName)
            .key(path)
            .contentType("application/json")
            .build();
        s3Client.putObject(putRequest, RequestBody.fromBytes(buffer));
        logger.info("Seeded configuration to S3: s3://" + s3BucketName + "/" + path);

        // Return the seeded content as a stream
        ResponseInputStream<GetObjectResponse> s3Object = s3Client.getObject(getRequest);
        return s3Object;
      }
    } catch (IOException e) {
      logger.severe("IO error reading config from S3 [" + path + "]: " + e.getMessage());
      e.printStackTrace();
      return null;
    } catch (Exception e) {
      logger.severe("Error reading config from S3 [" + path + "]: " + e.getMessage());
      e.printStackTrace();
      return null;
    }
  }

  /**
   * Reads all bytes from an InputStream.
   */
  private static byte[] readAllBytes(InputStream inputStream) throws IOException {
    java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream();
    byte[] chunk = new byte[1024];
    int bytesRead;
    while ((bytesRead = inputStream.read(chunk)) != -1) {
      buffer.write(chunk, 0, bytesRead);
    }
    return buffer.toByteArray();
  }

  /**
   * Reads and parses the ops.json configuration from Amazon S3.
   * Replaces the previous approach of writing to a local temp file and reading
   * via {@code JsonInputStream(File)}.
   */
  public static OpMetadataList getOpListFromConfig() {
    try (InputStream is = getInputStreamFromS3("ops.json")) {
      if (is == null) {
        logger.severe("Could not obtain InputStream for ops.json from S3");
        return null;
      }
      Gson gson = new Gson();
      BufferedReader reader = new BufferedReader(new InputStreamReader(is));
      OpMetadataList opList = gson.fromJson(reader, OpMetadataList.class);
      return opList;
    } catch (IOException e) {
      e.printStackTrace();
      return null;
    }
  }

  /**
   * Reads and parses the reservations.json configuration from Amazon S3.
   * Replaces the previous approach of writing to a local temp file and reading
   * via {@code JsonInputStream(File)}.
   */
  public static ReservationList getReservationListFromConfig() {
    try (InputStream is = getInputStreamFromS3("reservations.json")) {
      if (is == null) {
        logger.severe("Could not obtain InputStream for reservations.json from S3");
        return null;
      }
      Gson gson = new Gson();
      BufferedReader reader = new BufferedReader(new InputStreamReader(is));
      ReservationList reservationList = gson.fromJson(reader, ReservationList.class);
      return reservationList;
    } catch (IOException e) {
      e.printStackTrace();
      return null;
    }
  }

}
