# Phileas Policy

Phinder uses the Phileas library to perform PII detection. You can provide a custom Phileas policy in JSON format using the `-p` or `--policy` option.

## Example Policy

A policy defines which identifiers (PII types) to enable.

```json
{
  "identifiers": {
    "emailAddress": {
      "emailAddressFilterStrategies": [
        {
          "strategy": "REDACT",
          "redaction": "[[EMAIL]]"
        }
      ]
    },
    "ssn": {
      "ssnFilterStrategies": [
        {
          "strategy": "REDACT",
          "redaction": "[[SSN]]"
        }
      ]
    }
  }
}
```

## Applying the Policy

```bash
java -jar phinder.jar -i input.txt -p my-policy.json
```

## Default Policy

If no policy is provided, Phinder uses a default policy that enables these identifiers:

`age`, `bankRoutingNumber`, `bitcoinAddress`, `city`, `county`, `creditCard`, `currency`, `date`, `deviceIdentifier`, `driversLicense`, `ein`, `emailAddress`, `firstName`, `healthPlanMemberId`, `hospital`, `ibanCode`, `ipAddress`, `itin`, `macAddress`, `mbi`, `medicalRecordNumber`, `passportNumber`, `phoneNumber`, `phoneNumberExtension`, `ssn`, `state`, `streetAddress`, `surname`, `trackingNumber`, `url`, `vin`, `zipCode`

`itin` is enabled with `onlyValidRanges`, so only ITINs in the ranges the IRS issues are reported. `healthPlanMemberId`, `medicalRecordNumber`, and `deviceIdentifier` use Phileas's built-in cue words (such as `member ID`, `MRN`, and `S/N`) and value patterns; a value counts only after a cue word, except a device UDI in GS1 or HIBCC format.

These identifiers are not in the default policy and need a custom policy:

- `canadaSin`: matches any nine-digit number that passes the Luhn check, so an unformatted U.S. Social Security number that passes it would be reported as a SIN.
- `npi` and `deaNumber`: identify healthcare providers rather than patients. Any value in their format with a valid check digit matches, which about one in ten arbitrary values in that format have, such as ten-digit invoice numbers beginning with 1 or 2.
- `person` and `pheyes`, which need a PhEye model, and `dictionaries`, `identifiers`, and `sections`, which need your own terms or patterns.

To scan for them, list them in your policy along with any defaults you want to keep:

```json
{
  "identifiers": {
    "canadaSin": { "onlyValidPrefixes": true },
    "npi": {},
    "deaNumber": {}
  }
}
```

A policy passed with `--policy` replaces the default policy; it is not merged with it.

Detection is probabilistic. Review the findings against your own data before relying on them.
