// Test only. Ephemeral key pairs; no private key persisted.
import { generateKeyPair, exportJWK, SignJWT } from 'jose';
import { writeFileSync } from 'node:fs';
const {privateKey, publicKey} = await generateKeyPair('ES256',{extractable:true});
const other = await generateKeyPair('ES256');
const now=1797206400;
const claims={iss:'bcm-test',aud:'jianqu-home-test',sub:'device-test',installationId:'install-test',environment:'TEST',revision:8,leaseEnd:now+172800,iat:now,exp:now+86400};
const hdr={alg:'ES256',kid:'test-key',typ:'jianqu-lease-test+jwt'};
const sign=(p={},h={},k=privateKey)=>new SignJWT({...claims,...p}).setProtectedHeader({...hdr,...h}).sign(k);
const good=await sign();
const parts=good.split('.');
const tampered=parts[0]+'.'+Buffer.from(JSON.stringify({...claims,revision:99})).toString('base64url')+'.'+parts[2];
const alg=await new SignJWT(claims).setProtectedHeader({...hdr,alg:'HS256'}).sign(new Uint8Array(32));
const vectors=[['valid',true,good],['tampered',false,tampered],['wrong-key',false,await sign({}, {},other.privateKey)],['wrong-kid',false,await sign({},{kid:'other'})],['wrong-type',false,await sign({},{typ:'JWT'})],['wrong-alg',false,alg],['wrong-issuer',false,await sign({iss:'other'})],['wrong-audience',false,await sign({aud:'api'})],['wrong-device',false,await sign({sub:'another'})],['wrong-install',false,await sign({installationId:'another'})],['wrong-env',false,await sign({environment:'PROD'})],['expired',false,await sign({iat:now-100,exp:now})],['too-long',false,await sign({exp:now+86401})],['beyond-lease',false,await sign({leaseEnd:now+100,exp:now+101})],['future-issued',false,await sign({iat:now+1})],['stale-revision',false,await sign({revision:7})],['embedded-key',false,await sign({},{jwk:await exportJWK(publicKey)})]];
writeFileSync('public.jwk',JSON.stringify(await exportJWK(publicKey)));
writeFileSync('vectors.tsv',vectors.map(([n,ok,t])=>[n,ok,t].join('\t')).join('\n')+'\n');
console.log('Generated '+vectors.length+' signed/negative vectors (ephemeral keys).');

